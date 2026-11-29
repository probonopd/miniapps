/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package core

import (
	"strings"
	"unicode"

	"golang.org/x/text/unicode/norm"
)

// Characters that do not decompose into a base letter plus a mark but have
// a conventional ASCII spelling (what python-slugify's unidecode produces).
var transliterations = map[rune]string{
	'ß': "ss", 'ø': "o", 'Ø': "O", 'æ': "ae", 'Æ': "AE", 'œ': "oe", 'Œ': "OE",
	'ð': "d", 'Ð': "D", 'þ': "th", 'Þ': "TH", 'ł': "l", 'Ł': "L", 'đ': "d", 'Đ': "D",
	'°': "deg", '&': "and", 'µ': "u", '€': "EUR", '£': "PS", '%': "%",
}

// Slugify matches HA's cv.slugify: lowercase ASCII words joined by "_",
// so that entity IDs come out identical to HA's for the same names.
func Slugify(s string) string {
	var sb strings.Builder
	for _, r := range norm.NFD.String(s) {
		if t, ok := transliterations[r]; ok {
			sb.WriteString(t)
			continue
		}
		if unicode.Is(unicode.Mn, r) {
			continue
		}
		if r < 128 {
			sb.WriteRune(r)
		}
	}
	var out strings.Builder
	sep := false
	for _, r := range strings.ToLower(sb.String()) {
		if r >= 'a' && r <= 'z' || r >= '0' && r <= '9' {
			if sep && out.Len() > 0 {
				out.WriteByte('_')
			}
			sep = false
			out.WriteRune(r)
		} else {
			sep = true
		}
	}
	return out.String()
}

// ValidEntityID reports whether s has the form domain.object_id with slug
// parts, as HA's valid_entity_id does.
func ValidEntityID(s string) bool {
	domain, object, ok := strings.Cut(s, ".")
	if !ok || domain == "" || object == "" {
		return false
	}
	return Slugify(domain) == domain && Slugify(object) == object
}

func SplitEntityID(s string) (domain, object string) {
	domain, object, _ = strings.Cut(s, ".")
	return
}
