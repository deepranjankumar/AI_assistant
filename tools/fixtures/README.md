# Speech fixtures for the acceptance run

16 kHz mono WAV files copied to the device by `scripts/acceptance` so the speech and meeting
pipelines can be tested without anyone having to speak.

| File | Content | Origin |
|---|---|---|
| `cmd_meet_distributor_pratham.wav` | "कल मुझे डिस्ट्रीब्यूटर से मिलना है।" | Synthesised with the Piper hi_IN Pratham voice (`tools/speech-eval/make_test_audio.py`) |
| `cmd_remind_bank_priyamvada.wav` | "आज शाम चार बजे बैंक को कॉल करने की याद दिलाना।" | Piper hi_IN Priyamvada voice |
| `cmd_doctor_pratham.wav` | "परसों सुबह दस बजे डॉक्टर के पास जाना है।" | Piper hi_IN Pratham voice |
| `meeting.wav` | A 35-second two-voice Hinglish meeting about Patna sales, dispatch days, a rate card and a deposit | Both Piper voices, alternating |
| `jfk.wav` | English sample | whisper.cpp samples (public domain) |

The Piper voices were trained on data under CC BY-NC-SA 4.0; these files are for testing only.
