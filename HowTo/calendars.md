# How to connect calendars

Euraika-Notetaker uses your calendars to show upcoming meetings, fill in titles and attendees, and recognize calls with meeting links. It only **reads** your calendars and never modifies them.

You can combine **multiple calendars and accounts at the same time** — for example, your Mac calendars, one or more CalDAV accounts (such as Infomaniak), and published ICS links (such as Microsoft 365 / Outlook or Google Calendar). Every individual calendar can be toggled on or off in **Settings → Connections → Calendars**.

---

## 1. Mac system calendars (macOS)

On macOS, Euraika-Notetaker reads every calendar already configured in Apple's **Calendar** app.

1. Open **Settings → Connections → Calendars**.
2. Click **Allow** (or **Manage**) next to **Calendar access** and grant access in macOS System Settings.
3. Click the calendar summary row (for example *"Work · Example account"*) to expand the list and check or uncheck individual calendars.

![Mac calendars collapsed in Settings → Connections → Calendars](images/calendars-mac-collapsed.png)

> **Note on Microsoft 365 in Apple Calendar:** Microsoft began disabling Exchange Web Services (EWS) in October 2026, and many organizations also block Apple Internet Accounts without IT approval. If your work Microsoft 365 account cannot be added to macOS Internet Accounts, use the **ICS link** method below instead.

---

## 2. CalDAV accounts (Infomaniak, iCloud, Nextcloud, Fastmail, …)

Works on **Mac, Windows, and Linux**. You can add several CalDAV accounts at once.

1. Open **Settings → Connections → Calendars**.
2. Expand the calendar list (on Mac, click the summary row) and click **Add a calendar account**.
3. Enter your **Server**, **Username**, and **Password**, then click **Sign in**.
4. Euraika-Notetaker discovers all event calendars on that account and adds them to your calendar list.

![Signing in to a CalDAV calendar account](images/calendars-caldav-form.png)

Once connected, each calendar from that account appears in the list alongside your other calendars and can be toggled on or off individually:

![Connected CalDAV account and multiple calendars in Settings](images/calendars-connected.png)

### Provider settings

| Provider | Server | Username | Password |
| --- | --- | --- | --- |
| **Infomaniak** | `sync.infomaniak.com` | Your sync ID (looks like `AB12345`, shown at `config.infomaniak.com` — **not** your email address) | An **app password** if 2FA is enabled, otherwise your Infomaniak password |
| **iCloud** | `caldav.icloud.com` | Your Apple Account email address | An **app-specific password** from `account.apple.com` |
| **Nextcloud** | `https://your-nextcloud-host/remote.php/dav` | Your Nextcloud username | An app password (recommended) or account password |
| **Fastmail** | `caldav.fastmail.com` | Your Fastmail email address | A Fastmail app password with CalDAV access |

### Security & keychain

CalDAV passwords are stored **only** in your operating system's keychain (macOS Keychain, Windows Credential Manager, or Linux Secret Service). If no keychain is available (for example on a minimal Linux desktop without a secret service), Euraika-Notetaker refuses to save the password rather than storing it in plain text.

---

## 3. Microsoft 365 / Outlook via ICS link

Works on **Mac, Windows, and Linux**, without needing an Azure/Entra app registration or IT admin consent — ideal for locked-down corporate Microsoft 365 tenants.

1. Sign in to **Outlook on the web** at `https://outlook.office.com/calendar`.
2. Open **Settings** (gear icon) → **Calendar** → **Shared calendars**.
3. Under **Publish a calendar**:
   - Select your calendar.
   - Choose **Can view all details**.
   - Click **Publish**.
4. Copy the **ICS** link (not the HTML link).
5. In Euraika-Notetaker, open **Settings → Connections → Calendars**, expand the list, and click **Add a calendar by link**.
6. Paste the ICS link and click **Connect**.

![Adding an Outlook / Microsoft 365 ICS calendar link](images/calendars-ics-link-form.png)

On Windows and Linux, the form also includes quick links directly to Google Calendar and Outlook calendar settings:

![Outlook calendar link form on Windows and Linux](images/calendars-outlook-ics.png)

> **Tips & limitations:**
> - Some organizations disable calendar publishing at the tenant level. If the *Publish a calendar* section is missing or greyed out, your IT policy blocks ICS publishing.
> - Treat the ICS URL like a password: anyone with the link can read your calendar. Euraika-Notetaker keeps it locally on your computer (sealed in the keychain where available) and refreshes it every 5 minutes.
> - You can unpublish the link in Outlook at any time to revoke access.

---

## 4. Google Calendar via ICS link

Works on **Mac, Windows, and Linux**.

1. Open [Google Calendar settings](https://calendar.google.com/calendar/r/settings).
2. Under **Settings for my calendars**, select your calendar.
3. Scroll to **Integrate calendar** and copy **Secret address in iCal format** (not the public address).
4. In Euraika-Notetaker, open **Settings → Connections → Calendars** → **Add a calendar by link**, paste the address, and click **Connect**.

---

## 5. Filtering & removing calendars

- **Choose which calendars appear:** Expand the calendar list in **Settings → Connections → Calendars** and toggle individual calendars on or off.
- **Hide events without a call link:** Enable **Hide events without a call link** to keep your agenda and reminders focused on online calls.
- **Remove a calendar link or account:** Click **Remove** next to the link or account in **Settings → Connections → Calendars**. Removing an account deletes its stored credentials and removes all of its calendars from Euraika-Notetaker.
