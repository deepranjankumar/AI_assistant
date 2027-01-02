# User manual

Screen text is English. Spoken replies are Hindi. You can speak or type in Hindi, English or
Hinglish.

## The day at a glance

| When | What happens |
|---|---|
| 06:30 | Morning briefing: notification, and spoken aloud if "Speak the morning briefing" is on |
| During the day | Reminders at the times you set; the assistant, tasks and meetings as you use them |
| 20:30 | "Deepranjan, how was your day?" Tap to do the evening review |
| After the review | Daily performance report and tomorrow's plan are saved in Reports |

Both times can be changed in Settings > Daily schedule.

## Dashboard

Today's date, your top three priorities with the reason for each, today's meetings, pending and
overdue counts, commitments, reminders, and recommendations. **Hear today's plan** reads the plan
in Hindi.

Priorities come from rules you can inspect, not from the AI: how close the deadline is, how
important you rated the task, whether it is a promise to someone, whether other tasks wait on it,
whether it moves a goal forward and how often it has been postponed. Each task shows its reason.

## AI Assistant

Type, or tap the microphone and speak. Recording stops when you pause.

| Say | What it does |
|---|---|
| "कल मुझे distributor से मिलना है" | Adds it to tomorrow's plan |
| "Kal shaam 6 baje Sharma ji ke saath meeting rakh do" | Schedules a meeting tomorrow at 18:00 |
| "Remind me to call the bank at 4 pm" | Sets a reminder |
| "याद रखना कि Verma Traders को 45 दिन का credit मिलता है" | Saves a fact to Memory |
| "GST return file kar diya" | Marks the matching task done; asks first if more than one could match |
| "आज मेरे कौन से काम बाकी हैं?" / "What meetings do I have tomorrow?" | Answers from your records |
| "मैं नया warehouse किराये पर लेने की सोच रहा हूँ, क्या यह सही रहेगा?" | Decision support (see below) |
| "I want to reach 50 distributors by next year" | Adds a goal |

Things to know:

- **Dates and times are read by the app itself**, not guessed by the AI: कल, परसों, Friday, अगले सोमवार,
  5 January, शाम 6 बजे, साढ़े चार बजे, 4 pm. If you give no time for a reminder, it asks.
- **Answers use only what you have saved.** If something is not saved, the assistant says so.
- **Without an AI model installed** the app is in basic mode: adding tasks, reminders and meetings
  by simple phrases and asking about your plan still work; your words are saved as spoken and not
  translated.
- The assistant changes only its own records, unless you switch on **phone actions** (next
  section). It cannot make payments.

## Talking to it like the phone's assistant

**The phone's own speech recognition is used first** (Settings > Phone actions > Use the phone's own speech
recognition, on by default). Where the phone has it, it writes Hindi, English and the mix of both best, and the
words appear on the sheet while you speak. It works on the phone without the internet, in the phone's speech
service (Google's on most phones), so the sound is handled there and not by this app's models. It needs the
phone's Hindi language pack: tap **Get Hindi for the phone's speech recognition** once, with the internet on.
When the phone has no such service, or no Hindi for it yet, the app's own models below listen instead.

**For fast answers install the "Streaming Hindi" speech model** (28 MB): Settings > AI models > Speech recognition
> Download, or run `bash scripts/phone.sh` in Termux, which fetches it with the other recommended models. With
it a spoken request is written in well under a second; with the older Whisper model alone it takes five to six
seconds on this phone.

**English requests need the "Whisper tiny" model as well** (44 MB, under Wake words; `bash scripts/phone.sh`
fetches it). The streaming model knows Hindi only. When it cannot make sense of a sentence, the small model checks
whether it was English and writes it ("play songs on YouTube", "open WhatsApp"). That takes about a second more,
and it is less sure than Hindi: speak English requests plainly, or say them in Hindi ("यूट्यूब पर गाने चलाओ").

It waits up to 1.4 seconds when you stop in the middle of a sentence, and ends after half a second when what
you said is already a complete request. When your request opens another app, it still finishes saying its answer.

You do not have to open the app. Make it the phone's assistant once:

1. **Settings > Phone actions > Choose** (in the app). Android's settings open.
2. Tap **Digital assistant app** and pick **Deepranjan AI**.

From then on the phone's assistant gesture opens a small sheet at the bottom of the screen that
beeps and listens. Which gesture that is depends on the phone and its settings: usually **press
and hold the power button**, or a swipe in from a bottom corner; a headset's voice button works
too. Say what you want ("call papa", "reply him that I will come at five", "what is planned
today?"). It does it, answers aloud in Hindi, shows the answer, and closes after a few seconds.
The orb shows what it is doing: it follows your voice while listening, turns while working and
breathes while speaking. **Tap it to take the turn**: while you speak, to say "I am done"; while the
assistant speaks or works, to interrupt it and say something else. Music pauses meanwhile. A pause of
about a second ends your request. If an answer takes long it says "एक मिनट, देख रहा हूँ" first.

A spoken reminder with a time is saved at once, in your own words; typed ones get an English title.

When it asks "Send it?" it beeps and listens again, and shows Yes and No buttons.

**After an answer it keeps listening for five seconds** ("Anything else?"), so you can go on without
pressing anything. Say nothing, or "बस" / "thank you", and it closes. (Settings > Phone actions > Keep
listening after an answer.)

Everyday requests are done at once, in Hindi, English or a mix:

| Say | What happens |
|---|---|
| "कितने बजे हैं" / "what is the date" / "बैटरी कितनी है" | It tells you |
| "सुबह 6 बजे का अलार्म लगा दो" / "set a timer for 10 minutes" | Sets it in the phone's clock app. Without a time, it asks |
| "दस मिनट बाद दवा लेने की याद दिलाना" | A reminder, counted from now |
| "टॉर्च जला दो" / "आवाज़ कम करो" / "गाना बंद करो" / "next song" | Does it |
| "WhatsApp खोलो" / "open camera" | Opens the app |
| "पटना जंक्शन का रास्ता दिखाओ" | Opens your map app |
| "google GST rate on cement" | Opens the search in your browser, which does use the internet |

The last three need **Allow phone actions** and an unlocked phone.

Several at once work too: "टॉर्च जला दो और पाँच मिनट का टाइमर लगाओ", "call papa and set an alarm for 6 am",
"कल बैंक जाना है और परसों 5 बजे Verma से मिलना है".

**Say it your own way.** The sentences above are examples, not a list you have to keep to. The usual
wordings are understood at once by fixed rules. Anything else ("यार यहाँ कुछ दिख नहीं रहा, ज़रा उजाला कर दो",
"शर्मा जी से बात करवा दो", "वो वीडियो वाला ऐप खोल दो") goes to the AI model, which is shown everything the phone
can do and chooses what to do. That takes about two seconds instead of a fraction of one, and a small
model on a phone sometimes chooses wrongly (about one request in ten, see TESTING.md), so it is trusted a
little less: a message or an email it chose is opened for you to send. A call is placed at once, by a rule or
by the model, and the name is said.

**Plans that become goals.** "हे जेनो, मेरे को operating system का अच्छा roadmap बनाओ और मेरे goal में set कर दो" makes a
step-by-step roadmap with the AI model on the phone and keeps it as a goal, with one task for each step and its weeks, one
after another (Goals and Tasks show them). Asking for it "from GPT" or "from Gemini" is fine: the phone cannot reach them
without the internet, so the assistant makes it itself.

**ChatGPT, Gemini and today's news.** "GPT से पूछो …" or "Gemini से पूछो …" opens that app, types the question,
waits for the answer and reads it out. "आज की top 10 खबरें बताओ" asks Gemini (or ChatGPT) and reads the news out. "… का
roadmap GPT से बनवा कर goal में डालो" asks ChatGPT for the plan and keeps its steps as your goal and tasks. This needs
**Press play** switched on (Settings > Phone actions) and you signed in to those apps; it takes 15 to 30 seconds.

**Short requests by rules, the rest by the AI model.** A request of up to six words ("टॉर्च जला दो") is done at once.
Anything longer ("Rapido book karo Premium Height se Meril tak") is understood by the AI model, which picks what you
meant from everything the phone can do, in about two seconds.

**Words it heard wrongly are read for what you meant.** Speech recognition often mishears names and English words said in
Hindi ("GPT" written "गपीटी"). The AI model is told to work out what was most likely meant and act on that, rather than
refuse or ask again.

**Work you dictate is saved at once.** A spoken task ("कल बैंक जाना है", "Friday ko supplier ka payment karna
hai"), a meeting with its day or hour ("Sharma ji se kal 5 baje milna hai") and a fact ("याद रखना कि Verma Traders
को 45 दिन का credit मिलता है") are understood by rules and saved immediately, in your own words. Work said
without a day or an hour ("बैंक जाना है", "bluetooth chalu karna hai") could also be something to do on the phone
now, so the AI model looks at it first, about two seconds: if it sees nothing to do on the phone, the task is
saved in your own words. Anything said with doubt, a condition, a "should I", or in the past goes to the AI
model as well. If you
prefer English titles written by the model for everything, switch off **Settings > Phone actions > Save what I
dictate at once**.

**Sums are answered at once and exactly**, spoken or typed, with lakh and crore understood:

| Say | Answer |
|---|---|
| "45000 पर 18% जीएसटी कितना होगा" | GST 8,100, total 53,100 |
| "53100 में से 18% जीएसटी निकालो" | 45,000 before tax, GST 8,100 |
| "2 लाख का 15 प्रतिशत" / "what percent of 9000 is 450" | 30,000 / 5% |
| "2500 पर 20% डिस्काउंट" | Discount 500, price 2,000 |
| "800 में खरीदा 1000 में बेचा, मुनाफा कितना" | Profit 200: 25% on cost, 20% margin |
| "5 लाख पर 12% ब्याज 2 साल" | Simple interest 1,20,000, total 6,20,000 |
| "1250 गुणा 36", "डेढ़ लाख प्लस ढाई हज़ार", "90000 को 12 से भाग दो" | 45,000 / 1,52,500 / 7,500 |

**What another app does is handed to that app.** Deepranjan AI itself stays offline; the other app uses
its own internet. These need **Allow phone actions** and an unlocked phone.

| Say | What happens |
|---|---|
| "play Kesariya" / "अरिजीत के गाने बजाओ" / "यूट्यूब पर हनुमान चालीसा चलाओ" / "भजन लगा दो" | Your music app, or YouTube, plays or searches it |
| "book rapido" / "ola bulao" / "कैब बुला दो" | Opens Rapido, Ola or Uber (whichever is installed). You choose the place and press Book there |
| "today top news" / "आज की खबरें सुनाओ" | Opens your news app, or today's top stories in the browser. It cannot read the news to you itself |
| "आज सोने का भाव क्या है" / "weather today" / "india ka score" | Looked up in your browser, in your own words |
| "Zomato से खाना मंगाओ" / "Amazon par order check karo" | Opens that app |
| "nearest ATM" / "नज़दीकी पेट्रोल पंप कहाँ है" | Shown in your map app |
| "wifi on karo" / "ब्लूटूथ चालू करो" / "hotspot on karo" | Puts that switch on screen; Android lets only you press it |
| "फोटो खींचो" / "video record karo" | Opens the camera ready |

**Writing** ("make a business plan for a second shop", "Verma को देरी के लिए पत्र लिखो", "meeting का agenda बना
दो", "Diwali offer ka advertisement likho"): the AI model writes about one page. It appears on screen as it is
written, which takes a minute or two on the phone, and is kept under Reports. Figures about your business that
it does not know are left as "[fill in]"; read it before you use it.

**Long speech.** It waits 1.4 seconds in a pause, and 2 seconds once you have been speaking for a while, so a
long sentence is not cut; a recording may last a minute. A long speech that says several things ("कल ... करना
है, उसके बाद ... और ...") is taken apart and every part is dealt with. A long question is answered whole, in up
to six finished sentences, and when you ask for advice or an analysis by voice it says the two or three points
that matter and one suggestion, instead of writing a report.

A question asked by voice is answered by voice only, in Hindi; the sheet shows the same Hindi words. (Typed
questions still get an English text as well.) If the answer takes more than about a second, it first says
"एक मिनट, देख रहा हूँ".

The model on the phone answers questions on any subject from what it knows, with no internet: facts, how
something is done, business and tax, science, health, history, language. Only what changes from day to day
(prices, news, weather) it cannot know, and it says so.

**Questions on any subject** (how GST credit works, a capital city, how to word a letter) are answered by the AI
model from what it knows. It is a small model that runs on the phone: it takes several seconds, it can be wrong,
and for anything that changes daily (prices, rates, news, weather) it says it cannot check.

The Hindi speech model is weak on English words. It may write "टॉर्च" as "टॉर" or "अलार्म" as "अलार में"; the
assistant knows these spellings. If a word is lost altogether it says so or asks, and you repeat it. What it
heard is always shown in quotes on the sheet.

- **The microphone is on only while the sheet is listening.** Nothing listens in between.
- On a locked phone it asks you to unlock first. "Allow on the lock screen" changes that; with it
  on, anyone holding the phone can give it commands.
- There is also an **"Ask Deep" tile** for the quick settings (pull down, edit tiles, add it), and
  **Try it now** in Settings opens the same sheet.
- The first request after a while is slower, because the speech model has to be loaded.

## Phone actions and "Hey Jeno"

Switch on **Settings > Phone actions > Allow phone actions**, then allow what you want to use:
Contacts and Phone for calls, notification access for WhatsApp messages. All of it is off until
you do.

| Say | What happens |
|---|---|
| "Call papa" / "पापा को कॉल करो" / "Sharma ji ko phone lagao" | Finds the contact and calls. If two contacts fit, or the name is unclear, it asks which one |
| "Read my last message" / "आखिरी मैसेज पढ़ो" | Reads out the newest WhatsApp message |
| "Analyse my last message" | Explains what it says, what the sender wants, tone and urgency, what to check before answering, and suggests a reply |
| "Reply him that I will come at five" / "isko reply karo ki main 5 baje aaunga" | Writes the reply in the language of the message, shows it, reads it out and asks **"Send it?"** |
| "Reply him" | Writes a short, non-committal reply itself and asks the same question |
| "Reply to papa that ..." | Answers papa's latest message, not the newest one |
| "Message papa that I will be late" / "पापा को मैसेज करो कि मैं लेट आऊँगा" / "Sharma ji ko SMS bhejo" | Opens the chat with that contact in WhatsApp (or your SMS app) with your words written. **You** press Send. Without the text it asks what to write |
| "Mail Verma ji that the quotation will come on Friday" | Writes the email and opens it in your mail app, filled in. You press Send |

When it asks "Send it?":

- **"yes" / "ok" / "हाँ" / "भेज दो"** sends exactly the text shown. On screen there are also Yes and No buttons.
- **"no" / "नहीं" / "मत भेजो"** cancels.
- **Anything else changes the draft** ("make it more polite", "say six instead of five") and it asks again.
- If you say nothing, nothing is sent.
- If the message came from a group, the reply goes to the whole group, and it says so before asking.

Names: it matches what you say to your contacts by sound, in Hindi or English ("पापा" finds
"Papa", "father" finds "Papa", "शर्मा जी" finds "Sharma Ji"). If you call someone by a name that is
not in the contact ("boss"), it asks once who that is and remembers. You can also set these under
**Settings > Phone actions > What you call people**.

**"Hey Jeno" (optional, off by default).** The assistant button above is the recommended way: it
needs no always-on microphone. If you want fully hands-free use anyway, switch on **Listen for
"Hey Jeno"** and you can speak without touching the phone: "Hey Jeno, call papa". (An iPhone hears
"Hey Siri" with a special low-power chip. Android keeps that chip for the phone's built-in
assistant, so an app like this one can only listen by keeping the microphone open.) Say the wake words and the request in one go, or say
"Hey Jeno", wait for the beep, then speak. It answers aloud in Hindi and, when it asks a question,
beeps and listens for your yes or no. If Deepranjan AI is the phone's assistant app and the phone is
unlocked, the same sheet opens as with the assistant button. On a locked phone, or with the screen
off, it answers by voice only and does not read or send messages.

- A notification stays visible the whole time it is listening, with a Stop button.
- It uses noticeably more battery, because the microphone is always open.
- After the phone restarts, Android does not allow it to start by itself: open the app once (a
  notification reminds you).
- It needs the small "Wake words" model (44 MB), which is not installed by default: Settings > AI
  models > Wake words, or `scripts/install-models.sh --only wake-tiny`.
- It was tuned and measured with synthetic voices only (see MODEL_SELECTION.md). How well it hears
  **your** voice in your rooms is something to try; if it mishears often, use the microphone
  button instead, which does not depend on the wake words.

What it will not do: press Send on a new message or an email (it writes them, you send them; only a
reply to a message that has just arrived is sent by the assistant itself, after your yes), or act
on anything it merely overheard.

## Daily Planner

The plan for any day: priorities with every detail (priority, deadline, duration, dependencies,
reason, status), a time-blocked schedule around your meetings and routines, anything that did not
fit, and conflicts such as overlapping meetings or a deadline that cannot be met. Use the arrows to
look at other days. **Save to Reports** keeps a copy.

At the bottom of the planner:

- **Reminders**: everything you asked to be reminded of, with its next time. Add one-off or
  repeating reminders (daily, weekdays, weekly), or remove them.
- **Daily routines**: fixed blocks that repeat, such as a morning walk or a stock check, on the
  days you choose. Tasks are planned around them.

## Tasks

Add with the **Task** button or by telling the assistant. For each task you can set a deadline (with
or without a time), the day you plan to do it, an estimate, importance from 1 to 5, a project, a
goal, tasks it must wait for, and whether it is a commitment to someone. Leave priority on "Decide
for me" unless you want to override the rules.

## Meetings

- **Schedule** adds a meeting to the calendar, as does telling the assistant.
- **Record a meeting** asks you to confirm that everyone present knows and agrees, then records. A
  red bar in the app and a permanent notification stay visible until you stop.
- After you stop, the phone transcribes and writes the report in the background and notifies you.
  A one-hour meeting can take a long time on a phone; keep it charging.
- Open the meeting to read the report and the transcript. **Action items and decisions are not
  added to your records until you tap to accept each one.**

The report is produced from an automatic transcript. Names, numbers and dates can be misheard;
check anything important against what you remember.

## Memory

Everything the assistant remembers about you, with where it came from. Search in Hindi or English;
it finds by meaning, not only by matching words. Tap an item to correct it, mark it confirmed or
unconfirmed, or delete it. Only what you tell the assistant, or accept from a meeting or review, is
stored.

## Projects and Goals

Create as many projects and categories as you like, for business or personal life. Tasks, goals
and meetings can belong to a project. A task linked to a goal gets extra weight in every plan, so
long-term aims are not crowded out by whatever is urgent.

## Evening review

Five questions, answered by typing or speaking:

1. What did you accomplish?
2. What did you fail to complete?
3. What new commitments did you make?
4. What problems occurred?
5. What are tomorrow's targets?

Then the app marks finished tasks done, moves unfinished ones to tomorrow, adds new commitments and
targets, and writes the daily performance report and tomorrow's plan. Two things are always asked
rather than assumed:

- if it is not clear which task you meant, it asks;
- if an unfinished task looks stale (postponed three times, fixed to a time that has passed, its
  project closed, or you said it may not be needed), it asks whether to keep or drop it.

"Lessons learned" are written by the AI from the problems you described and are labelled so.

## Decision support

Describe an idea or a choice. The result has three clearly separated parts:

- **Confirmed information**: facts from your own saved records
- **Your assumptions**: things you stated that have not been verified
- **AI-generated suggestions**: problem, opportunities, risks, resources, estimated time, expected
  outcomes, dependencies, next actions

It is advice from a small on-device model. It does not know current prices, laws or market facts.

## Reports

Every briefing, daily performance report, meeting report and decision analysis is kept here, with a
seven-day summary of completed tasks.

## Settings

- **Voice**: whether replies, briefings and reminders are spoken; which Hindi voice; which language
  you speak.
- **AI**: install, replace or remove models; threads; memory use; measure speed.
- **Heat protection**: the battery temperature at which the AI is stopped (see below).
- **Reliability**: what Android needs to allow for briefings and reminders to arrive on time.
- **Privacy**: offline lock, network isolation test, whether meeting audio is kept.
- **Backup**: one encrypted file protected by a password you choose. Restore replaces current data.
- **Delete my data**: removes everything from the phone.

## Heat protection

Running an AI model is the heaviest thing this app does, and it warms the phone. In **Settings >
Heat protection** you choose a temperature; the default is 42 °C. The card shows the current
reading.

When the battery reaches that temperature:

1. Whatever the AI is doing (an answer, a transcription, a meeting report, tuning) is stopped at
   once. Checks happen every three seconds while the AI works.
2. The models are unloaded from memory, and "Hey Jeno" listening is stopped if it was on (it
   starts again the next time you open the app after the phone has cooled).
3. You get a notification that says what was measured. If you were talking to the assistant, it
   tells you in Hindi that the phone is too hot.
4. Nothing new is started until the battery is 3 °C below the limit (39 °C for a limit of 42 °C).
   A second notification tells you when that has happened.
5. If the AI work has not stopped ten seconds after it was told to, the app closes its own process.
   That stops it for certain. Reminders and briefings are system alarms and still arrive.

What is not stopped: reminders, briefings, your tasks and plans (none of them need the model), and
a meeting that is being recorded. Recording is light work; the recording goes on, and its report is
prepared after the phone has cooled.

Things to know:

- The temperature is the **battery's**. It is the one temperature Android lets every app read. The
  processor is hotter than the battery while it works and the battery follows it slowly, so choose
  a limit a few degrees lower than what you would accept for the phone as a whole.
- Typical readings: 30 to 38 °C in ordinary use, around 40 °C while charging or in a hot room.
  If the AI stops too often, raise the limit one step. Above 45 °C a battery ages faster.
- "Off" switches off your own limit only. The AI is still stopped when Android itself reports
  severe heat.
- The app stops its own work. It cannot cool a phone that is hot for another reason (a game,
  charging in the sun); it only keeps from adding to it.
