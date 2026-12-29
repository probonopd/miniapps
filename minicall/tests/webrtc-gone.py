#!/usr/bin/env python3
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# A caller that disappears without hanging up (killed, crashed, network gone) must not leave the
# other side in the call with camera and microphone on. Two helpers connect on this machine; neither
# is given any sound or picture, as a babyphone's caller sends none, so only RTCP tells them that the
# other is there. The call must last as long as both run, then A is killed and B must end it.
#
#   webrtc-gone.py WORKDIR [HELPER]
import json, os, queue, socket, subprocess, sys, threading, time

here = os.path.dirname(os.path.abspath(__file__))
work = os.path.abspath(sys.argv[1])
helper = sys.argv[2] if len(sys.argv) > 2 else os.path.join(here, '..', 'helper', 'out', 'host', 'baresip')
# Longer than the helper's limit, so a call that stays silent but alive would be ended by mistake.
STAYS_S = 45
ENDS_WITHIN_S = 45
held = []


def media_socket(path):
	if os.path.exists(path):
		os.unlink(path)
	s = socket.socket(socket.AF_UNIX)
	s.bind(path)
	s.listen(4)
	held.append(s)

	def keep():
		while True:
			c = s.accept()[0]
			held.append(c)
			threading.Thread(target=lambda: all(iter(lambda: c.recv(65536), b'')), daemon=True).start()
	threading.Thread(target=keep, daemon=True).start()
	return path


def side(name, port):
	d = os.path.join(work, name)
	os.makedirs(d, exist_ok=True)
	mic, spk, cam, disp = (media_socket(os.path.join(d, n)) for n in ('mic', 'spk', 'cam', 'disp'))
	with open(os.path.join(d, 'config'), 'w') as f:
		f.write(f'''sip_listen 127.0.0.1:{port}
audio_source sockaudio,{mic}
audio_player sockaudio,{spk}
ausrc_channels 1
auplay_channels 1
video_source sockvideo,{cam}
video_display fakevideo,nil
sockvideo_display {disp}
''')
		for m in 'opus auconv auresamp sockaudio sockvideo fakevideo ice stun dtls_srtp account contact menu ctrl_stdio'.split():
			f.write(f'module {m}.so\n')
	open(os.path.join(d, 'accounts'), 'w').close()
	open(os.path.join(d, 'contacts'), 'w').close()
	p = subprocess.Popen([helper, '-f', d], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
		stderr=open(os.path.join(d, 'stderr'), 'w'), text=True)
	q = queue.Queue()

	def reader():
		for line in p.stdout:
			if line.startswith('{') and '"webrtc"' in line:
				q.put(json.loads(line))
	threading.Thread(target=reader, daemon=True).start()

	def cmd(c, params=None):
		p.stdin.write(json.dumps({'command': c, 'token': '1', **({'params': params} if params else {})}) + '\n')
		p.stdin.flush()

	def event(kind, timeout):
		end = time.time() + timeout
		while time.time() < end:
			try:
				e = q.get(timeout=max(0.1, end - time.time()))
			except queue.Empty:
				break
			if e.get('type') == kind:
				return e
		return None
	return p, cmd, event


a, a_cmd, a_event = side('A', 5391)
b, b_cmd, b_event = side('B', 5392)
failed = None
try:
	time.sleep(2)
	a_cmd('webrtc_offer')
	offer = a_event('OFFER', 30) or sys.exit('FAIL: no offer')
	b_cmd('webrtc_answer', {'type': 'offer', 'sdp': offer['sdp']})
	answer = b_event('ANSWER', 30) or sys.exit('FAIL: no answer')
	a_cmd('webrtc_remote', {'type': 'answer', 'sdp': answer['sdp']})
	if not b_event('ESTABLISHED', 30):
		sys.exit('FAIL: not connected')
	early = b_event('CLOSED', STAYS_S)
	if early:
		sys.exit('FAIL: a silent call was ended while the caller was there: %s' % early.get('param'))
	print('ok: still connected after %d s without sound or picture' % STAYS_S)
	a.kill()
	gone = time.time()
	end = b_event('CLOSED', ENDS_WITHIN_S)
	if not end:
		sys.exit('FAIL: the call goes on %d s after the caller disappeared' % ENDS_WITHIN_S)
	print('ok: ended %.0f s after the caller disappeared (%s)' % (time.time() - gone, end.get('param')))
finally:
	a.kill()
	b.kill()
