# DeskGhost

A pair of living eyes for the office desk, on a Moto G Power. Say **"Atlas"** and ask anything; answers appear as cards under the eyes.

## What it does
- **Reacts to the room** through the mic's loudness only (no audio is kept): a door slam startles it, laughter gets a happy double-blink, talking nearby draws its gaze, music makes it sway. It gets used to repeated noises.
- **Idle life**: breathing, wandering gaze that overshoots and settles, single/double/slow blinks, and every few minutes a curious tilt, a look around, a bounce or a squint. Mostly it does very little.
- **A day**: weekdays it stirs at 8:04 and wakes with a stretch at 8:05 (or earlier, from 7:30, if the office gets busy), shows a morning card with the weather, is brightest late morning, droops around 3pm, starts yawning before 4:58, and sleeps at 5:00. If the office is silent for 20 minutes it dozes and perks up when someone's back. Feelings linger: a noisy morning leaves it jumpy; "thanks" leaves it warm.
- **Tricks**: "do a trick", "wink", "get dizzy", "cross your eyes", "dance", "laugh", "bounce", "look around".
- **Talks** through the office fast node on Athena (Claude), and "remember…" / "tell Hermes…" through the node's Hermes passthrough. The app finds the office node on its own and holds no keys.
- **Research, Rose-style**: "Atlas, research quiet keyboards" (or two snaps, then ask). The research runs on Nexus in the Life OS research service (`/research` on port 8766, the same jobs Life OS shows); Nexus only takes jobs from Jon's own tailnet devices. A board slides in with the topic, a live orbit where every source read and block built becomes a point of light, the five stages as a timeline with the current one pulsing, and counters for sources, blocks and time; the eyes keep checking on it. One snap puts the board away; the work keeps going. When it lands the stages all light, the orbit flares, the eyes light up and the report turns in as cards: the summary first, then key points, sections, big-number tiles, bar and line charts that grow in, pictures, and the sources last as numbered rows that open on tap. Citations show as small lit numbers that match the sources. Atlas says one line, only into headphones. Snap or tap for the next card. While a report is up, "what about the quietest one?" updates it on Nexus. "Is the research done?", "show me the report" and "stop the research" work any time, for jobs started here or in Life OS. If Nexus can't be reached it keeps the topic; say "try again".
- **Updates itself**: every push to `main` builds a signed release; the app shows a banner, or say "Atlas, update".

Other commands: "what time is it", "weather", "take a nap", "wake up". Long-press the eyes for version and status.

The eyes follow the look of FluxGarage's RoboEyes (rounded eyes, tired/angry/happy lids, curious, laugh, confused, sweat), reimplemented from scratch for Android.
