# minigiro

Photos of a German paper invoice in, a bank transfer out: minigiro reads recipient, IBAN, amount and invoice
number, and shows them as a GiroCode for a banking app and as a filled-in transfer form ("Überweisungsträger")
to copy onto paper. For phones; German only.

- **Several photos per invoice.** One photo of the whole page, then close-ups of what it could not read (the small
  IBAN in the footer, the total). Every photo adds to what is known; a value read in several photos counts more.
- **A GiroCode printed on the invoice** is read and settles everything.
- **Offline.** No network permission, no camera permission (the phone's camera app takes the photos), no Google
  services: text recognition is [Tesseract](https://github.com/tesseract-ocr/tesseract) with its German model,
  run as a separate program (see below).
- **Checked, not guessed.** IBANs are verified by their check digits; a single unreadable digit is filled in only
  when exactly one lookalike digit makes the IBAN valid, and then marked for checking. The total is found by its
  label, its type size and arithmetic (net plus VAT). Invoices that mention a direct debit or a payment already
  made get a warning.
- **IBAN and BIC checked against each other.** The bank code in a German IBAN gives the bank and its BIC from the
  Bundesbank's register (`data/blz.txt`, rebuilt each quarter with `tools/blz.sh`). An IBAN whose bank code does not
  exist is marked unsure, a repair must give an existing bank, and a printed BIC that belongs to another bank than
  the IBAN's is flagged. The register's BIC is only compared with, never filled in: a BIC comes from the GiroCode
  or the invoice's text. The bank's own check of the account number (all Bundesbank methods, ported from
  [bav](https://github.com/bav-php/bav)) is the third check of a German IBAN.
- **Everything editable.** "Andere…" offers the other values the photos showed; what the user typed is never
  overwritten by a later photo.
- **Shared from other apps** ("Teilen", "Öffnen mit"): photos and PDF invoices start a new invoice each time;
  several photos shared at once are photos of that one invoice.

The result is shown full screen in landscape, one page at a time (swipe to change, pinch to zoom, tap to close):
the GiroCode, the EPC QR code (EPC069-12, version 002); the transfer form as laid down in the "Richtlinien für
einheitliche Zahlungsverkehrsvordrucke (2016)" of the Deutsche Kreditwirtschaft, Abbildung 2, filled in OCR-B; and
the same data as plain text. The form is for copying: the self-service terminals of German banks read paper slips
fed into them, not a screen.

Under the menu, "Eigene Kontodaten" fills the payer's part of the form.

## Building

```
sh minigiro/build.sh
sh minigiro/test.sh
```

`helper/build.sh` builds Tesseract and Leptonica with zig into one static program per processor
(`helper/ocr.cpp`: an 8-bit PGM on stdin, the recognized words with positions on stdout). It runs as a child
process of the app, packaged as `libocr.so`, because a musl program cannot be loaded into the app's process.
`ARCHS` chooses the processors (default `armv7 arm64`).

## Licenses

minigiro: MIT. Tesseract and its German model: Apache-2.0. Leptonica: BSD-2-Clause. ZXing: Apache-2.0. OCR-B:
Matthew Skala's build of Norbert Schwarz's Metafont source, public domain and a permissive license (Debian's
`fonts-ocr-b`). Bank register: Deutsche Bundesbank, Bankleitzahlendatei.
