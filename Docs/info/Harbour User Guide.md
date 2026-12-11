# Harbour: how to use it

Harbour keeps track of who has which item from the supply room. A phone on a stand in the room runs it. You tap your ID card, scan the items you are taking or returning, then tap your card again to confirm.

Part 1 is for everyone. Part 2 is for admins.

---

## Part 1: Taking and returning items

### The short version

1. **Tap your ID** on the back of the phone.
2. **Scan the label** on each item: the Harbour label (a code like INV-000123) or the item's own QR code.
3. Tap **Finish**, check the two lists, then **tap your ID again** to confirm.

Nothing is saved until that last tap.

### Step by step

**1. Sign in.** On the start screen, hold your ID card against the back of the phone. If "Checking your card…" shows for a moment, wait; Harbour is looking your card up.

**2. Scan your items.** Your session opens with a 3-minute timer (the ring at the top right).
- Hold each item's label in front of the camera. Harbour works out on its own whether you are **taking** the item or **returning** it, and it lands in the right list.
- Scanned the wrong thing? Tap **×** next to it to take it off the list.
- If you scan a product barcode that several items share, Harbour asks **"Which one is it?"** Tap the matching one, or scan that item's Harbour label instead.
- If you return an item someone else was holding, the list shows a note such as "Held by Mark G., returned by you". That is fine; it is just recorded.

**3. Finish and confirm.** Tap **Finish · N items**. Check both lists, then **tap your ID** on the orange panel. You'll see **"You're all set"**. Changed your mind? Tap **Back to scanning**.

**4. Done.** The screen goes back to the start by itself after 5 seconds, so the next person can tap in.

### If something goes wrong

| You see | What it means | What to do |
|---|---|---|
| **Time ran out** | The 3 minutes ended before you confirmed. Items you were taking are marked *unverified* under your name. Items you were returning didn't change. | Tell an admin, who sorts it out in *Needs attention*. Next time, confirm before the timer runs out. |
| **Someone's still signed in** | You tapped while another person's session was open. | Tap **Wait** and let them finish. **End theirs, start mine** ends their session and marks their items unverified, so only use it if they walked away. |
| **Harbour doesn't know this card** | Your card isn't on Harbour's list. | Check with whoever issues ID cards. |
| **This card isn't active** | The card itself is switched off or expired. | Check with whoever issues ID cards. |
| **Your Harbour access is paused** | Your card works, but Harbour access is switched off. | Ask a Harbour admin. |
| **This item was removed. Ask an admin.** | The item was taken out of use. | Put it aside and tell an admin. |
| **Cancel** asks "Discard N items?" | Leaving now records nothing. | Tap **Keep scanning** to go back. |

### The line at the bottom of the start screen

Harbour works without a network. Everything you do is saved on the phone and sent when it can.

| It says | Meaning |
|---|---|
| **Synced** | Everything has been sent. |
| **Syncing · N waiting** | Sending now. |
| **Offline · N changes waiting** | No network. That's fine; keep using it. |
| **Not syncing · … · tell an admin** | Something is wrong with the connection. Keep using Harbour, and tell an admin. |
| **Not connected** | This phone was never connected. Tell an admin. |

---

## Part 2: For admins

Tap an admin card to open the admin home. You have 1 minute without a touch before it goes back to the start screen. Card taps do nothing while you're in the admin screens: tap **Sign out** first.

From the admin home you can:

### Start a session
Take or return items yourself, same as Part 1.

### Register items
1. **Step 1, barcode or QR code**
   - Scan the product's barcode if it has one (it's for reference only), or tap **No barcode**.
   - If the item already carries its own QR code, tap **Use the item's own QR code** and scan it. That QR becomes the item's Harbour label, so you don't need to print one.
2. **Step 2, name it.** Type a name people will recognise ("Cordless drill") and tap **Register item**.
3. **Done.**
   - With an INV code: make a label with the code shown and stick it on the item now. People scan this label, not the store barcode.
   - With a QR code: nothing to print.

Notes:
- QR codes starting with "INV-" are refused (that prefix is Harbour's own), and so is a QR already used by another item.
- If Harbour says the phone has no labels left, connect it to the network so it can get more, or register the item with its own QR code.

### Remove an item
For items that are lost, broken or no longer used. Removing never deletes anything: the item disappears from scans and lists, its code is never reused, and exports still include it.
1. Find the item in the list (search by name or code) and tap it.
2. Pick a reason: **Lost**, **Broken**, **No longer used** or **Other** (Other needs a short note). Tap **Remove**.

Harbour won't remove an item that someone is holding, that's waiting to be confirmed as returned, or that's in an open session. It tells you which. Removed items are listed under **Removed** at the bottom, marked **Unavailable**: tap one to **Restore** it.

### Needs attention
Things only an admin can settle. The admin home shows a button with a count when there are any.
- **A session ran out.** Pick what really happened: *they took them*, *they're still in the room*, or *they're missing*.
- **This phone and the server disagree** about an item. Pick **Keep the server's** or **Use this phone's**.

Offline, you only see this phone's own sessions.

### People
Search for someone, then use two switches:
- **Admin**: makes them a Harbour admin.
- **Can use Harbour**: switch it off and their card stops working in Harbour. If they still hold items, Harbour asks first, and the items stay under their name until returned.

The only remaining admin can't be switched off or demoted. Full names show only while the phone is online.

### Export data
Makes a copy of Harbour's data (a database copy and a spreadsheet of items and holders) and opens the share menu.
- **It includes people's names and what they hold.** Share it only with people who should see it.
- It isn't a backup until you save or send it somewhere off the phone.

### Connection
Shows when the phone last synced and how many changes are waiting.
- **Sync now**: try straight away.
- **Change address**: enter a new server address and the phone's key. The old connection stays until the new one checks out, and nothing waiting is lost.
- **Disconnect this phone**: Harbour keeps working offline. You'll need the address and key to reconnect.
- "Not encrypted" means the address starts with http. Switch to an https address when IT provides one.

---

## Setting up a new phone

1. Install the Harbour app given to you by whoever manages Harbour. Treat the app file like a key: don't email it or leave it in shared folders.
2. Open Harbour. It shows **Connect once to get started** and connects by itself.
3. If it says **Can't find the server address** or **Can't reach the server**:
   - check the phone is on the same network as the server, then tap **Try again**, or
   - tap **Change address** and enter the server's IP address and the phone's key.
4. Once it has connected, card taps work, and the phone keeps working offline after that.
5. Turn on NFC if Harbour asks (**Open NFC settings**), and allow the camera when asked.
