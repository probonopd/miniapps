/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

// Text recognition of one photo for minigiro, as a child process of the app: a static musl program cannot be
// loaded into the app's Dalvik process (other libc ABI), and a crash here does not take the app with it.
//
//   ocr TESSDATA_DIR LANG PSM [VARIABLE=VALUE ...] < photo.pgm
//
// stdin: one 8-bit grayscale binary PGM (P5), already cropped and scaled by the app, so that no image library
// is needed here. stdout: one line per recognized word,
//   LINE <tab> CONFIDENCE <tab> X <tab> Y <tab> W <tab> H <tab> TEXT
// where LINE numbers the text lines in reading order: the app rebuilds the lines from that, and needs the
// boxes and confidences to merge several photos of the same invoice.
//
//   ocr --serve TESSDATA_DIR LANG
//
// Server mode: the model is loaded once and many images are recognized one after the other, as loading it
// costs more than reading a small crop. Per request, on stdin:
//   PSM <space> NVARS <newline>, then NVARS lines VARIABLE=VALUE, then one PGM as above.
// Per request, on stdout: the word lines as above, then a line "." ; a failed request answers with
// "!message" and "." and the next request is still served. End of input ends the program.

#include <tesseract/baseapi.h>
#include <tesseract/resultiterator.h>
#include <leptonica/allheaders.h>

#include <cstdio>
#include <cstdlib>
#include <cctype>
#include <cstring>
#include <map>
#include <memory>
#include <string>
#include <vector>

static int fail(const char *what)
{
	std::fprintf(stderr, "ocr: %s\n", what);
	return 1;
}

// One whitespace separated token of a PNM header, skipping "#" comments.
static bool pnmToken(FILE *in, std::string &out)
{
	out.clear();
	int c;
	for (;;) {
		c = std::fgetc(in);
		if (c == '#') {
			while (c != '\n' && c != EOF) {
				c = std::fgetc(in);
			}
		} else if (c == EOF) {
			return false;
		} else if (!std::isspace(c)) {
			break;
		}
	}
	while (c != EOF && !std::isspace(c)) {
		out += static_cast<char>(c);
		c = std::fgetc(in);
	}
	return true;
}

// Reads one P5 PGM from in; false with err set when it is not one.
static bool readPgm(FILE *in, std::vector<unsigned char> &pixels, int &w, int &h, const char *&err)
{
	std::string magic, ws, hs, maxs;
	if (!pnmToken(in, magic) || magic != "P5" || !pnmToken(in, ws) || !pnmToken(in, hs) ||
	    !pnmToken(in, maxs) || maxs != "255") {
		err = "stdin is not an 8-bit binary PGM";
		return false;
	}
	w = std::atoi(ws.c_str());
	h = std::atoi(hs.c_str());
	if (w <= 0 || h <= 0 || w > 20000 || h > 20000) {
		err = "bad image size";
		return false;
	}
	pixels.resize(static_cast<size_t>(w) * h);
	if (std::fread(pixels.data(), 1, pixels.size(), in) != pixels.size()) {
		err = "image data cut short";
		return false;
	}
	return true;
}

// Recognizes the image and prints the word lines to out; false with err set on failure.
static bool recognize(tesseract::TessBaseAPI &api, std::vector<unsigned char> &pixels, int w, int h, FILE *out,
                      const char *&err)
{
	api.SetImage(pixels.data(), w, h, 1, w);
	// The app scales photos so that body text is about 30 px high, which is what 300 dpi gives; without a
	// resolution Tesseract guesses one from the text size and warns on stderr.
	api.SetSourceResolution(300);
	if (api.Recognize(nullptr) != 0) {
		err = "recognition failed";
		return false;
	}

	std::unique_ptr<tesseract::ResultIterator> it(api.GetIterator());
	if (!it) {
		return true;
	}
	int line = -1;
	do {
		if (it->IsAtBeginningOf(tesseract::RIL_TEXTLINE)) {
			line++;
		}
		std::unique_ptr<char[]> word(it->GetUTF8Text(tesseract::RIL_WORD));
		if (!word) {
			continue;
		}
		int x0, y0, x1, y1;
		it->BoundingBox(tesseract::RIL_WORD, &x0, &y0, &x1, &y1);
		std::fprintf(out, "%d\t%.0f\t%d\t%d\t%d\t%d\t%s\n", line, it->Confidence(tesseract::RIL_WORD), x0, y0,
		             x1 - x0, y1 - y0, word.get());
	} while (it->Next(tesseract::RIL_WORD));
	return true;
}

// One request line may not be longer than this; a longer one is garbage and not worth buffering.
static const size_t MAX_LINE = 4096;

static bool readLine(FILE *in, std::string &line)
{
	line.clear();
	int c;
	while ((c = std::fgetc(in)) != EOF && c != '\n') {
		if (line.size() < MAX_LINE) {
			line += static_cast<char>(c);
		}
	}
	return c != EOF || !line.empty();
}

static int serve(const char *tessdata, const char *lang)
{
	setMsgSeverity(L_SEVERITY_NONE);
	tesseract::TessBaseAPI api;
	if (api.Init(tessdata, lang, tesseract::OEM_LSTM_ONLY) != 0) {
		return fail("cannot load the language data");
	}
	// Variables keep their value until changed again, so a whitelist of one request would apply to all later
	// ones: the first value seen of every variable ever set is kept and put back before each request.
	std::map<std::string, std::string> defaults;
	std::vector<unsigned char> pixels;
	std::string line;
	while (readLine(stdin, line)) {
		for (const auto &d : defaults) {
			api.SetVariable(d.first.c_str(), d.second.c_str());
		}
		const char *err = nullptr;
		int psm = 0, nvars = 0;
		char extra;
		if (std::sscanf(line.c_str(), "%d %d %c", &psm, &nvars, &extra) != 2 || psm < 0 || psm > 13 || nvars < 0 ||
		    nvars > 64) {
			// Without a trustworthy header the stream cannot be resynchronized.
			std::printf("!bad request header\n.\n");
			std::fflush(stdout);
			return 1;
		}
		for (int i = 0; i < nvars; i++) {
			std::string var;
			if (!readLine(stdin, var)) {
				std::printf("!request cut short\n.\n");
				std::fflush(stdout);
				return 1;
			}
			if (err != nullptr) {
				continue;
			}
			size_t eq = var.find('=');
			std::string name = var.substr(0, eq);
			std::string old;
			if (eq == std::string::npos || !api.GetVariableAsString(name.c_str(), &old)) {
				err = "unknown variable";
				continue;
			}
			if (defaults.find(name) == defaults.end()) {
				defaults[name] = old;
			}
			if (!api.SetVariable(name.c_str(), var.c_str() + eq + 1)) {
				err = "cannot set variable";
			}
		}
		int w = 0, h = 0;
		const char *imageErr = nullptr;
		if (!readPgm(stdin, pixels, w, h, imageErr)) {
			// The image bytes are not consumed, so the stream is out of sync and nothing sensible can follow.
			std::printf("!%s\n.\n", imageErr);
			std::fflush(stdout);
			return 1;
		}
		api.SetPageSegMode(static_cast<tesseract::PageSegMode>(psm));
		if (err == nullptr) {
			recognize(api, pixels, w, h, stdout, err);
		}
		if (err != nullptr) {
			std::printf("!%s\n", err);
		}
		std::printf(".\n");
		std::fflush(stdout);
	}
	return 0;
}

int main(int argc, char **argv)
{
	if (argc == 4 && std::strcmp(argv[1], "--serve") == 0) {
		return serve(argv[2], argv[3]);
	}
	if (argc < 4) {
		return fail("usage: ocr TESSDATA_DIR LANG PSM [VARIABLE=VALUE ...] < photo.pgm | ocr --serve TESSDATA_DIR LANG");
	}
	std::vector<unsigned char> pixels;
	int w, h;
	const char *err = nullptr;
	if (!readPgm(stdin, pixels, w, h, err)) {
		return fail(err);
	}

	// Leptonica reports missing image format libraries that the raw pixels never need; stderr is for real errors.
	setMsgSeverity(L_SEVERITY_NONE);
	tesseract::TessBaseAPI api;
	if (api.Init(argv[1], argv[2], tesseract::OEM_LSTM_ONLY) != 0) {
		return fail("cannot load the language data");
	}
	api.SetPageSegMode(static_cast<tesseract::PageSegMode>(std::atoi(argv[3])));
	for (int i = 4; i < argc; i++) {
		const char *eq = std::strchr(argv[i], '=');
		if (eq == nullptr || !api.SetVariable(std::string(argv[i], static_cast<size_t>(eq - argv[i])).c_str(), eq + 1)) {
			std::fprintf(stderr, "ocr: unknown variable %s\n", argv[i]);
			return 1;
		}
	}
	if (!recognize(api, pixels, w, h, stdout, err)) {
		return fail(err);
	}
	return 0;
}
