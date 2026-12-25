# Signed source config (`glassplayer-sources-v1`)

Lifecycle: living

The app ships no addon hostnames. A small signed JSON document, fetched at runtime, supplies
addon URL templates. The app trusts it only if the detached signature verifies against the public
key baked in at build time.

## Build-time inputs

| BuildConfig field | Gradle property / env | Meaning |
|---|---|---|
| `SOURCE_CONFIG_URL` | `GP_SOURCE_CONFIG_URL` | https URL of the config body (empty = feature off) |
| `SOURCE_CONFIG_PUBKEY` | `GP_SOURCE_CONFIG_PUBKEY` | base64 X.509 (SubjectPublicKeyInfo) P-256 public key |
| `TMDB_API_KEY` | `GP_TMDB_API_KEY` | built-in TMDB key; a key the user saves in Settings always wins |

CI passes these from `secrets.GP_TMDB_API_KEY`, `secrets/vars.GP_SOURCE_CONFIG_URL`,
`vars/secrets.GP_SOURCE_CONFIG_PUBKEY`. Values are plain strings inside the APK: treat the TMDB key
as extractable (use a free, rate-limited key) and the public key as public.

## Document format

```json
{
  "schema": "glassplayer-sources-v1",
  "minVersion": 111,
  "sources": [
    { "id": "a", "name": "Source A", "template": "https://example.invalid/{rd_key}/manifest.json" }
  ]
}
```

- `minVersion`: app `versionCode` required; a config with `minVersion` above the running app is rejected.
- `template`: must be `https` with a host and contain `{rd_key}`; the app substitutes the URL-encoded Real-Debrid key.
- Max 64 KiB, max 32 sources. Unknown fields are ignored.

## Signature

`<URL>.sig` holds base64 of the DER-encoded `SHA256withECDSA` (P-256) signature over the exact
bytes of the body. The signature is verified before the body is parsed. Any failure (network,
signature, format, http template, too-new `minVersion`) keeps the cached last-good config, stored
in app-private storage and re-verified on every load.

## Signing

```bash
pip install cryptography
tools/sign-source-config.py --gen-keypair ~/gp-keys      # refuses paths inside the repo
export GP_SOURCE_CONFIG_PRIVKEY=~/gp-keys/source-config-private.pem
tools/sign-source-config.py sources.json                 # writes sources.json.sig
```

Upload `sources.json` and `sources.json.sig` side by side. Never commit the private key.

## Rotation

1. Generate a new keypair; set the new public key as `GP_SOURCE_CONFIG_PUBKEY`; ship an app build.
2. Keep signing with the old key until the old app versions are retired (old apps cannot verify the new key).
   To serve both generations, host two URLs (one per key) and ship the matching URL per build.
3. A build with a new public key discards the old cache automatically (it no longer verifies).
