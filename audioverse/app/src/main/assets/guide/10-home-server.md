# Home server

AudioVerse can stream the music and videos on your own computer at home, through a **Jellyfin** or **Emby** media server: on your home Wi-Fi, or away from home through a VPN or Cloudflare.

## Connecting

1. Open **Library** and tap **Server**.
2. Fill in one or both addresses: your server's **home or VPN address**, and its **Cloudflare address** (which must start with https).
3. Type your **Username** and **Password**.
4. If your Cloudflare address is protected by Cloudflare Access, add the **Client ID** and **Client secret**.
5. Tap **Connect**.

Android may ask for **Nearby devices** (or **Local network**) so AudioVerse can reach your server on Wi-Fi. That permission is never used for location.

Once you're connected, the **Server** button shows **●**. Your server's songs appear in a **Home server** folder in Library, and its videos in **Video › Watch**.

## How your login is kept safe

- Your password is used once to sign in and is never saved.
- The sign-in token and Cloudflare keys are stored encrypted on this phone.
- They're sent only as hidden request headers, never inside a web address.

## The home address and your VPN

The home address usually isn't encrypted, so AudioVerse only uses it while your phone's VPN is on. That keeps your login off public networks.

**Trusted home Wi-Fi** (off by default) also allows the home address on any Wi-Fi. Turn it on only if you use the home address without a VPN, and never on public Wi-Fi.

## Data saver

- **Data saver** has the server send smaller files (MP3 192k audio, 4 Mbps video).
- **Auto Data saver on mobile data** (on by default) keeps full quality on Wi-Fi and uses smaller streams on cellular.

**Reload library** fetches the latest songs. **Sign out** removes the saved login from the phone.

## If something goes wrong

- **Can't reach the server.** At home, check the server computer is on. Away, check your VPN is on, or that Cloudflare is set up.
- **Home address needs your VPN on.** Turn the VPN on, or switch on Trusted home Wi-Fi while you're on your own network.
- **Android is blocking local-network access.** Open your phone's Settings, then Apps › AudioVerse › Permissions › Nearby devices, and choose **Allow**.
- **Cloudflare Access refused the app.** Check the Client ID and secret.

If your phone is lost, revoke its sign-in from your media server's dashboard, and the Cloudflare service token from Cloudflare.
