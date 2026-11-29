/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

/*
 * The controls of a camera as its kernel driver offers them: Android's camera stack passes on few or none of them
 * (on a box with a HAL1 driver only a digital zoom), while the V4L2 driver (uvcvideo for USB cameras, any other
 * for others) has them all. Nothing here knows a particular camera or driver: the controls, their ranges and menu
 * entries are what the driver reports. They can be read and set on a second open of the device node while the
 * camera HAL streams from it.
 *
 * A child process of the app (a static musl binary cannot be loaded into an Android process), one command per line
 * on stdin, each answer ends with a line ".":
 *   find                 dev <path> <busy> <driver> <card>   one line per capture device with controls; busy 1:
 *                                                            something streams from it now (the camera on the
 *                                                            screen, when several are attached)
 *   list <path>          class <id> <name>                   a group of controls (V4L2 control class)
 *                        ctrl <id> <type> <min> <max> <step> <default> <value> <flags> <name>
 *                        item <id> <index> <label>           the entries of a menu control
 *   set <path> <id> <v>  ok | err <errno> <message>
 * EOF on stdin ends it.
 */

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <linux/videodev2.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

static int xioctl(int fd, unsigned long request, void *arg)
{
	int r;
	do {
		r = ioctl(fd, request, arg);
	} while (r < 0 && errno == EINTR);
	return r;
}

/* Names and labels go on one line each, so no line breaks may come through from the driver. */
static void print_clean(const char *s, size_t max)
{
	for (size_t i = 0; i < max && s[i]; i++) {
		putchar(s[i] == '\n' || s[i] == '\r' ? ' ' : s[i]);
	}
}

static int has_controls(int fd)
{
	struct v4l2_queryctrl q;
	memset(&q, 0, sizeof q);
	q.id = V4L2_CTRL_FLAG_NEXT_CTRL;
	return xioctl(fd, VIDIOC_QUERYCTRL, &q) == 0;
}

/*
 * Whether another open of the node streams: setting the format the device has now changes nothing, and drivers
 * refuse it with EBUSY while buffers are in use. That tells which of several cameras is the one on the screen,
 * without knowing how Android's camera ids map to device nodes.
 */
static int busy(int fd, uint32_t caps)
{
	struct v4l2_format f;
	memset(&f, 0, sizeof f);
	f.type = caps & V4L2_CAP_VIDEO_CAPTURE ? V4L2_BUF_TYPE_VIDEO_CAPTURE : V4L2_BUF_TYPE_VIDEO_CAPTURE_MPLANE;
	if (xioctl(fd, VIDIOC_G_FMT, &f) != 0) {
		return 0;
	}
	return xioctl(fd, VIDIOC_S_FMT, &f) != 0 && errno == EBUSY;
}

/*
 * The extended control calls, with the control's class as "which": they reach controls of every class (the
 * simple VIDIOC_G_CTRL only those a driver maps), on old kernels as well as on new ones.
 */
static int get_control(int fd, uint32_t id, int32_t *value)
{
	struct v4l2_ext_control c;
	struct v4l2_ext_controls cs;
	memset(&c, 0, sizeof c);
	memset(&cs, 0, sizeof cs);
	c.id = id;
	cs.ctrl_class = V4L2_CTRL_ID2CLASS(id);
	cs.count = 1;
	cs.controls = &c;
	if (xioctl(fd, VIDIOC_G_EXT_CTRLS, &cs) != 0) {
		return -1;
	}
	*value = c.value;
	return 0;
}

static int set_control(int fd, uint32_t id, int32_t value)
{
	struct v4l2_ext_control c;
	struct v4l2_ext_controls cs;
	memset(&c, 0, sizeof c);
	memset(&cs, 0, sizeof cs);
	c.id = id;
	c.value = value;
	cs.ctrl_class = V4L2_CTRL_ID2CLASS(id);
	cs.count = 1;
	cs.controls = &c;
	return xioctl(fd, VIDIOC_S_EXT_CTRLS, &cs);
}

static void find(void)
{
	DIR *d = opendir("/dev");
	if (!d) {
		return;
	}
	struct dirent *e;
	while ((e = readdir(d))) {
		if (strncmp(e->d_name, "video", 5) != 0) {
			continue;
		}
		char path[300];
		snprintf(path, sizeof path, "/dev/%s", e->d_name);
		int fd = open(path, O_RDWR | O_NONBLOCK);
		if (fd < 0) {
			continue;
		}
		struct v4l2_capability cap;
		memset(&cap, 0, sizeof cap);
		if (xioctl(fd, VIDIOC_QUERYCAP, &cap) == 0) {
			uint32_t caps = cap.capabilities & V4L2_CAP_DEVICE_CAPS ? cap.device_caps : cap.capabilities;
			/* A camera delivers pictures; a codec (memory to memory) both takes and delivers them, and a USB
			 * camera's metadata node delivers none. */
			int camera = (caps & (V4L2_CAP_VIDEO_CAPTURE | V4L2_CAP_VIDEO_CAPTURE_MPLANE))
					&& !(caps & (V4L2_CAP_VIDEO_OUTPUT | V4L2_CAP_VIDEO_OUTPUT_MPLANE | V4L2_CAP_VIDEO_M2M
							| V4L2_CAP_VIDEO_M2M_MPLANE));
			if (camera && has_controls(fd)) {
				printf("dev %s %d ", path, busy(fd, caps));
				print_clean((const char *)cap.driver, sizeof cap.driver);
				putchar(' ');
				print_clean((const char *)cap.card, sizeof cap.card);
				putchar('\n');
			}
		}
		close(fd);
	}
	closedir(d);
}

static void list(const char *path)
{
	int fd = open(path, O_RDWR | O_NONBLOCK);
	if (fd < 0) {
		printf("err %d %s\n", errno, strerror(errno));
		return;
	}
	struct v4l2_queryctrl q;
	memset(&q, 0, sizeof q);
	q.id = V4L2_CTRL_FLAG_NEXT_CTRL;
	while (xioctl(fd, VIDIOC_QUERYCTRL, &q) == 0) {
		uint32_t id = q.id;
		if (q.type == V4L2_CTRL_TYPE_CTRL_CLASS) {
			printf("class %" PRIu32 " ", id);
			print_clean((const char *)q.name, sizeof q.name);
			putchar('\n');
		}
		/* 64 bit, string and compound controls are not settings a menu could offer. */
		int shown = !(q.flags & V4L2_CTRL_FLAG_DISABLED) && (q.type == V4L2_CTRL_TYPE_INTEGER
				|| q.type == V4L2_CTRL_TYPE_BOOLEAN || q.type == V4L2_CTRL_TYPE_MENU
				|| q.type == V4L2_CTRL_TYPE_INTEGER_MENU || q.type == V4L2_CTRL_TYPE_BUTTON);
		if (shown) {
			int32_t value;
			if (q.type == V4L2_CTRL_TYPE_BUTTON || (q.flags & V4L2_CTRL_FLAG_WRITE_ONLY)
					|| get_control(fd, id, &value) != 0) {
				value = q.default_value;
			}
			printf("ctrl %" PRIu32 " %u %d %d %d %d %d %" PRIu32 " ", id, q.type, q.minimum, q.maximum, q.step,
					q.default_value, value, q.flags);
			print_clean((const char *)q.name, sizeof q.name);
			putchar('\n');
			if (q.type == V4L2_CTRL_TYPE_MENU || q.type == V4L2_CTRL_TYPE_INTEGER_MENU) {
				for (int i = q.minimum; i <= q.maximum; i++) {
					struct v4l2_querymenu m;
					memset(&m, 0, sizeof m);
					m.id = id;
					m.index = (uint32_t)i;
					/* Menus may have holes: an index the driver refuses is not offered. */
					if (xioctl(fd, VIDIOC_QUERYMENU, &m) != 0) {
						continue;
					}
					printf("item %" PRIu32 " %d ", id, i);
					if (q.type == V4L2_CTRL_TYPE_MENU) {
						print_clean((const char *)m.name, sizeof m.name);
					} else {
						printf("%lld", (long long)m.value);
					}
					putchar('\n');
				}
			}
		}
		q.id = id | V4L2_CTRL_FLAG_NEXT_CTRL;
	}
	close(fd);
}

static void set(const char *path, uint32_t id, int32_t value)
{
	int fd = open(path, O_RDWR | O_NONBLOCK);
	if (fd < 0) {
		printf("err %d %s\n", errno, strerror(errno));
		return;
	}
	if (set_control(fd, id, value) == 0) {
		printf("ok\n");
	} else {
		printf("err %d %s\n", errno, strerror(errno));
	}
	close(fd);
}

int main(void)
{
	char line[512];
	while (fgets(line, sizeof line, stdin)) {
		line[strcspn(line, "\r\n")] = 0;
		char path[300];
		unsigned long id;
		long value;
		if (strcmp(line, "find") == 0) {
			find();
		} else if (sscanf(line, "list %299s", path) == 1) {
			list(path);
		} else if (sscanf(line, "set %299s %lu %ld", path, &id, &value) == 3) {
			set(path, (uint32_t)id, (int32_t)value);
		} else {
			printf("err %d unknown command\n", EINVAL);
		}
		printf(".\n");
		fflush(stdout);
	}
	return 0;
}
