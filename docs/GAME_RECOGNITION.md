# Game Recognition

## Library v1
- Scans launchable apps exposed by Android package visibility.
- Uses `ApplicationInfo.CATEGORY_GAME` as a best-effort automatic game signal.
- Apps with another declared category are grouped as Normal; undefined categories are Unrecognized.
- Manual overrides are stored locally with SharedPreferences and take precedence over automatic classification.
- Manual choices are never treated as permission to apply performance changes.

## Android visibility
The manifest declares a launcher-intent query instead of requesting the broad `QUERY_ALL_PACKAGES` permission. This intentionally limits the library to apps Android exposes as launcher activities. Hidden, non-launchable, or otherwise filtered packages may not appear.

## Limitations
Some games do not declare `CATEGORY_GAME`; classify those manually. Foreground tracking and automatic profile activation are not part of this milestone.