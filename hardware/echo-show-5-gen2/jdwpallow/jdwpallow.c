/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
/*
 * Adds "allow SOURCE su:unix_stream_socket connectto" to a binary SELinux policy, for every type that has one of the
 * given attributes or is one of the given types. Usage: jdwpallow IN OUT SOURCE...
 *
 * Why: the rooted boot image runs adbd in the su domain and makes every app debuggable (ro.debuggable=1). Each app's
 * JDWP thread then tries once a second to reach adbd's @jdwp-control socket, and the enforcing app domains are
 * refused every time; over days millions of audit messages wore down logd and adb until the Echo was unreachable.
 * Stock Android allows exactly this connection on debuggable builds, with adbd in its own domain; here it is su.
 */
#include <sepol/policydb/avtab.h>
#include <sepol/policydb/ebitmap.h>
#include <sepol/policydb/hashtab.h>
#include <sepol/policydb/policydb.h>
#include <sepol/policydb/services.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void die(const char *msg, const char *arg) {
	fprintf(stderr, "jdwpallow: %s%s\n", msg, arg ? arg : "");
	exit(1);
}

/* Adds the permission bit to the allow rule source -> target:class, creating the rule when there is none. */
static int allow(policydb_t *p, uint16_t source, uint16_t target, uint16_t cls, uint32_t perm) {
	avtab_key_t key = {.source_type = source, .target_type = target, .target_class = cls,
		.specified = AVTAB_ALLOWED};
	avtab_datum_t *d = avtab_search(&p->te_avtab, &key);
	if (d != NULL) {
		if (d->data & perm) {
			return 0;
		}
		d->data |= perm;
		return 1;
	}
	avtab_datum_t nd = {.data = perm};
	if (avtab_insert(&p->te_avtab, &key, &nd) != 0) {
		die("cannot insert a rule", NULL);
	}
	return 1;
}

int main(int argc, char **argv) {
	if (argc < 4) {
		die("usage: jdwpallow IN OUT SOURCE...", NULL);
	}
	FILE *in = fopen(argv[1], "rb");
	if (in == NULL) {
		die("cannot read ", argv[1]);
	}
	policydb_t p;
	struct policy_file pf;
	policy_file_init(&pf);
	pf.type = PF_USE_STDIO;
	pf.fp = in;
	if (policydb_init(&p) != 0 || policydb_read(&p, &pf, 0) != 0) {
		die("not a binary policy: ", argv[1]);
	}
	fclose(in);

	type_datum_t *su = hashtab_search(p.p_types.table, "su");
	class_datum_t *cls = hashtab_search(p.p_classes.table, "unix_stream_socket");
	if (su == NULL || cls == NULL) {
		die("policy has no su type or unix_stream_socket class", NULL);
	}
	perm_datum_t *perm = hashtab_search(cls->permissions.table, "connectto");
	if (perm == NULL && cls->comdatum != NULL) {
		perm = hashtab_search(cls->comdatum->permissions.table, "connectto");
	}
	if (perm == NULL) {
		die("unix_stream_socket has no connectto", NULL);
	}
	uint32_t bit = 1U << (perm->s.value - 1);

	int added = 0;
	for (int a = 3; a < argc; a++) {
		type_datum_t *t = hashtab_search(p.p_types.table, argv[a]);
		if (t == NULL) {
			die("no such type or attribute: ", argv[a]);
		}
		if (t->flavor == TYPE_ATTRIB) {
			/* Every plain type with the attribute: the kernel policy's rules name types, not attributes. */
			ebitmap_node_t *n;
			unsigned int i;
			ebitmap_for_each_positive_bit(&p.attr_type_map[t->s.value - 1], n, i) {
				if (p.type_val_to_struct[i]->flavor == TYPE_TYPE) {
					added += allow(&p, i + 1, su->s.value, cls->s.value, bit);
				}
			}
		} else {
			added += allow(&p, t->s.value, su->s.value, cls->s.value, bit);
		}
	}

	FILE *out = fopen(argv[2], "wb");
	if (out == NULL) {
		die("cannot write ", argv[2]);
	}
	pf.fp = out;
	if (policydb_write(&p, &pf) != 0 || fclose(out) != 0) {
		die("cannot write ", argv[2]);
	}
	fprintf(stderr, "jdwpallow: %d rule(s) added, policy version %u\n", added, p.policyvers);
	policydb_destroy(&p);
	return 0;
}
