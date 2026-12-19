# AudioVerse on audioverse.jaygordonai.com (Home TV anywhere)

Nothing here is live until you do these steps. About 15 minutes, all in the Cloudflare dashboard plus one terminal.

1. **Access app for the new hostname.** Zero Trust → Access → Applications → Add → Self-hosted.
   Domain `audioverse.jaygordonai.com`. Policy: **Allow**, Include → Emails → your email(s) only (one-time PIN login).
   Copy the app's **Application Audience (AUD) tag**. Note your team domain (`<team>.cloudflareaccess.com`, under Settings → Custom pages / team domain).
2. **Allow the Worker into the tunnel.** Edit the existing `media.jaygordonai.com` Access app: keep the Service Auth policy, and use the same AudioVerse service token (or make a new one just for this Worker, safer: you can revoke it alone).
3. **Configure.** `ACCESS_TEAM_DOMAIN` is already set to `jaygordonai.cloudflareaccess.com`. Then from `web/home-proxy/`:
   ```
   npx wrangler secret put ACCESS_AUD
   npx wrangler secret put CF_ACCESS_CLIENT_ID
   npx wrangler secret put CF_ACCESS_CLIENT_SECRET
   npx wrangler deploy
   ```
   Wrangler adds the custom domain and certificate automatically.
4. **Test.** Open https://audioverse.jaygordonai.com → email PIN → TV → Home TV · Emby. The address fills in as `…/emby`; sign in with your Emby user.
   A private/incognito window without the PIN login must not show the page.

Undo: Workers & Pages → audioverse-home → Delete, and delete the Access app. The tunnel and Emby are unaffected.
