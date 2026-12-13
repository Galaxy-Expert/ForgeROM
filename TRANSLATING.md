# Translating ForgeROM

All user-facing text lives in Android string resources, so translating does not require writing app code.

1. Open the ForgeROM Translation Tool on GitHub Pages (`https://galaxy-expert.github.io/ForgeROM/`) or copy `app/src/main/res/values/strings.xml` to `app/src/main/res/values-<code>/strings.xml` (for example `values-de` for German or `values-pt-rBR` for Brazilian Portuguese).
2. Translate only the text between the tags. Do not change `name="..."` attributes.
3. Keep format placeholders such as `%1$s` and `%2$d` intact.
4. Escape apostrophes with a backslash: `don\'t`. Do not start a value with `?` or `@` without escaping (`\?`, `\@`).
5. Push changes or open a pull request against `main`. The build automatically registers valid language folders and checks string resources before compiling.

Missing strings fall back to English.

## Local Build Note
If building locally in Android Studio, ensure the locale tag is present in `res/xml/locales_config.xml` and `res/values/supported_languages.xml` (the GitHub workflow regenerates both automatically from `values-*` folders).
