# ArchiTV-for-Archillect

ArchiTV is an independent Android TV and Android app for the public [Archillect TV](https://archillect.com/tv) channel. It plays the original live artwork, with the original SoundCloud soundtrack available on demand. No account is required.

On TV, use the remote to start the channel and open playback controls. On a phone or tablet, tap the artwork to show controls. Playback stops when you leave the app; restarting playback returns you to the live channel rather than an earlier position. Where the device supports selecting third-party screensavers, ArchiTV can also run as a silent screensaver.

<a href='https://play.google.com/store/apps/details?id=space.linuxct.architv&hl=en_US&pcampaignid=pcampaignidMKT-Other-global-all-co-prtnr-py-PartBadge-Mar2515-1'><img alt='Get it on Google Play' src='https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png'/></a>

<a href='https://www.apkmirror.com/apk/linuxct/architv-for-archillect/'><img alt='Get it on APKMirror' src='https://i.imgur.com/oaneurM.png'/></a>

## Build and verify

Use JDK 17 and install Android SDK Platform 37.2 and Build Tools 36.0.0. The app supports Android 8.1 and later and targets Android 16.

```sh
./gradlew :app:lintDebug :app:assembleDebug :app:bundleRelease
```

Before publishing an update:

- Test the launcher banner, D-pad focus and Back, media keys, playback, soundtrack, loss of connectivity, Home/return, and Ambient Mode on Google TV or Android TV. Include an older or low-RAM device and check the handheld launcher too.
- Sign the release bundle with the existing upload key. Generate unaltered TV screenshots from that build and confirm the TV distribution settings in Play Console.
- Confirm permission from the website owner to distribute the embedded experience and the rights to use the artwork, music, and branding in the store listing. A public URL is not permission. See the [Play Developer Program Policy](https://support.google.com/googleplay/android-developer/answer/18265346).
- Review the content rating and Data safety answers against the live third-party content and soundtrack. Publish the [privacy policy](POLICY.md) as a public HTTPS page and link it in Play Console.
