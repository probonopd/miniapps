# minidial

A photo of an invitation to a phone conference in, the conference dialed out: minidial reads the dial-in numbers
and the codes (meeting ID, conference ID, access code, room, participant ID, passcode, PIN) from a photo of a
computer screen or a screenshot, and dials them. For phones; German user interface, invitations in German or
English (Zoom, Teams, Webex, Google Meet, ordinary conference bridges).

- **Two ways to dial.**
  - *This phone:* one tap on "Anrufen". The number and codes go to the phone's own dialer. Before each code
    there is a wait (`;`), so the dialer asks "Töne senden?" when the voice menu wants the next code: the length of
    the announcements is not known, so no guessed pauses. A "one tap" string from the invitation
    (`+49…,,85123456789#,,,,*482913#`) is used as it is, but only if its codes match the labeled ones.
  - *Another phone,* by touch tones from the loudspeaker into its microphone. A landline takes the whole number
    this way after the dial tone. A `+` cannot be sent as a tone, so it becomes `0…` in the phone's own country,
    `00…` abroad, `011…` from North America. A mobile phone only takes the codes, once the call is connected: one
    button per code, pressed when the voice menu asks.
- **The right number.** The phone's own country first (from the SIM, without one the region set for the phone),
  and among those a free one. Otherwise the first number of the invitation. All found numbers are shown, and any can be chosen.
- **Numbers easy to dial by hand.** As the old DIN 5008 wrote them: country code, area code and subscriber
  number apart, each in pairs of digits from the right (`07 11 6 11 11`, `+49 30 25 55 77 88`), so no group is
  longer than two or three digits. German area codes (2 to 5 digits) come from the Bundesnetzagentur's list
  (`data/vorwahlen.txt`, rebuilt with `tools/vorwahlen.sh`); abroad only the country code is set apart (and
  North America's three-digit area codes).
- **Several photos per invitation.** Each photo adds its text; a second photo brings what the first missed.
- **Checked, not guessed.** Digits Tesseract misreads (O, l, I, Z, S, B) are taken as digits only inside a word
  that is mostly digits. A one tap string with a misread `#` is dropped. The moderator's or host's PIN is never
  taken. Teams' meeting ID is only for its app, so phones get the conference ID.
- **Saved for later.** "Speichern, um später anzurufen" keeps a conference (numbers, chosen number, codes as
  corrected) under a name; "Gespeicherte Konferenzen" lists them, a tap shows one for calling, "Löschen" removes
  it. Stored only in the app's own files (`conferences.json`), never backed up.
- **Everything editable.** Codes typed by hand replace the recognized ones, including in the one tap string.
- **Offline.** No network permission, no camera permission (the phone's camera app takes the photos), no Google
  services. The only permission is placing calls. Text recognition is
  [Tesseract](https://github.com/tesseract-ocr/tesseract) with its German and English models, run as a separate
  program (`helper/`, its own copy of minigiro's, built the same way).
- **Screens, not paper.** Photos are reduced with filtering, which also smooths the moiré of the screen's pixel
  grid. Dark screens (light text) are inverted.

## Build

    helper/build.sh armv7 && helper/build.sh arm64 && sh build.sh

Needs what every mini app needs (see the top-level README), plus cmake, ninja and zig for the helper.

## Test

    sh test.sh                          # parser, number choice, dial strings, tones; no device
    sh test/read.sh IMAGE [CALLING_CODE] # a real photo or screenshot through the host helper, as the phone reads it
