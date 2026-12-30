# Master Book

An Android player for listening to books in progress with the screen off and taking spoken notes from any Bluetooth or wired headphones.

The screens are web files in `site/web`. After changing them, run `python3 tools/stamp.py` and push: the app picks them up when it next starts, with no install.

A push to `main` that touches the installed part (`app/`) builds a signed APK and posts it under Releases. The app checks for one each time it starts and offers it with an Install button.

No book text, notes or recordings belong in this repository.
