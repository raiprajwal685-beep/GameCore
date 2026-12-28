# Signing key

Android only installs an APK over an earlier build when both are signed with the same key. A plain
CI build gets a new random debug key every run, so each one is refused as an update ("package
conflicts with an existing package"). GameCore therefore signs its debug builds with one fixed key.

- `gamecore-signing.enc` is that key (a PKCS12 keystore), encrypted with AES-256 (PBKDF2, 600000
  iterations). It is useless without the passphrase, which is **not** in this repository.
- The passphrase is the GitHub Actions secret `GAMECORE_SIGNING_PASSPHRASE`. It is also the keystore
  password and the key password. Keep a copy somewhere safe: GitHub cannot show a secret again.
- `EXPECTED_SHA256` is the fingerprint of the key's certificate. CI fails if the built APK carries
  any other certificate, so a wrong or changed key cannot slip through unnoticed.

Decrypt for a local build (key alias `gamecore`):

    export GAMECORE_SIGNING_PASSPHRASE='<the passphrase>'
    openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass env:GAMECORE_SIGNING_PASSPHRASE \
      -in signing/gamecore-signing.enc -out signing/gamecore.keystore
    gradle assembleDebug

Replacing the key (new passphrase, new `.enc`, new `EXPECTED_SHA256`) means every phone must
uninstall GameCore once before the next install.
