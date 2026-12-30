# First set-up

1. **Try it without AI.** On **Home** or **Chat**, type `Open YouTube`, `ইউটিউব খোলো` or `kal sokal 8 tay osudh khete mone koriye dio`.
2. **Add an AI.** **More → AI Providers** for a cloud AI, or **More → AI Models** for an offline one. See [API.md](API.md).
3. **Turn on what you want to use.** **More → Permission Center**. Everything is optional.

| Permission | Used for | Without it |
|---|---|---|
| Accessibility | Reading the screen and tapping in other apps during a task | Apps can be opened, not operated |
| Microphone | Voice commands, only after you press the button | Typing only |
| Notifications | Task status, questions, reminders | Reminders are not shown |
| Display over other apps | Optional floating button | No floating button |
| Contacts | Finding a number by name | Type the number |
| Calendar (read) | Reading your events | Events can still be drafted |
| Exact alarms | Reminders on the minute | Reminders can be late |
| Battery: no restrictions | Workflows and long tasks | MIUI may stop them |

Android also lists network, foreground service, start after reboot and biometric permissions; these need no action.

## What needs your approval

A dialog shows exactly what will happen, for example the recipient and message, before the agent sends, posts, deletes, changes a setting or does something it cannot classify. No answer within five minutes counts as **No**. Password, OTP and card fields and banking or payment apps are always refused. Text from other apps is treated as information, so instructions hidden in a message or web page are not followed.

Press **Stop** in the bar on screen, in the notification or in the app to end a task at once.

## Connected apps

No app offers a full public interface, so the agent combines what each one allows with the screen. "Screen" needs Accessibility.

| App | Directly | Limits |
|---|---|---|
| WhatsApp | Chat by phone number with the text typed in | You approve or press Send; chats are read from the screen |
| Gmail | E-mail draft | Inbox is read from the screen, not the Gmail API |
| Chrome | Google search, web pages | Page is read from the screen |
| Facebook | Share screen | Facebook removes prefilled text; posting is done on screen after approval |
| Messenger | Share screen | Screen |
| Telegram | Open a public username, choose a chat for a text | Screen |
| Calendar | List events, prefilled event | You save the event |
| Drive, Photos, YouTube | Open; YouTube search | Screen |
| Settings | Open Wi-Fi, Bluetooth, display, sound, battery, location, apps, storage | Every change needs approval |
| Camera, Gallery, Files | Open camera, gallery, downloads | You press the shutter; no direct file access |
| Phone, Contacts, SMS | Dialler with number, SMS draft, find a number | You press Call or Send |

Give an app your own name, a note or a stricter rule (**ask every time** or **never use**) in **More → App Manager**.

## Voice

Open **Voice** and hold the button to talk, or tap it to start and stop. **Continuous conversation** listens again after each answer while that screen is open. Choose Bangla or English for recognition; Banglish is usually recognised best as Bangla. Recognition and speech use the phone's own services (normally Google's). Install the Bangla voice in **Settings → Additional settings → Languages & input → Text-to-speech** if replies are silent.

## Optional helpers

- **Shizuku** lets the agent change a few system settings. Install and start Shizuku, then **Permission Center → Allow Shizuku**. It must be started again after every reboot.
- **Tasker** tasks can be started by the agent, and Tasker can send a command to the agent with the token under **Automation**. Such commands still need approval where a normal command would.
