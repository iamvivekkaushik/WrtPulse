# Translating WrtPulse

WrtPulse ships in English, German, Spanish, Brazilian Portuguese, Russian, Simplified Chinese, Indonesian and Italian. Every word the app writes
is a string resource under `app/src/main/res/values/`; a translation is the same files under
`values-<lang>/`
(`values-de/`, `values-pt-rBR/`). Translations are done on
[Hosted Weblate](https://hosted.weblate.org/projects/wrtpulse/), which reads the English files
and sends each language back as a pull request.

## For translators

Translate at <https://hosted.weblate.org/projects/wrtpulse/>: sign in, pick your language,
then a component (one per screen area, listed under "Setting up Weblate" below).

- **Read the comment above each string.** It says where the text appears and what each
  placeholder holds. Weblate shows it as the string's explanation.
- **Placeholders stay:** `%1$s`, `%2$d`, `%%`. You may move them inside the sentence, never
  drop, add or renumber them.
- **Text in `backticks` stays as it is:** it is a command, a path or a uci option the router
  understands. So do OpenWrt's own words: package names (`nlbwmon`, `dnsmasq`), uci sections
  and values (`radio0`, `wan`), protocol and standard names (DHCP, 802.11s, WPA3), brand names
  (WireGuard, AdGuard Home) and units (ms, MB, Mbit/s).
- **Keep it short.** Much of the text sits in chips, tags and one-line rows. When two wordings
  are both right, take the shorter one.
- **Plurals:** fill in every form Weblate asks for in your language. Where your "one" form
  also covers 21, 31… (Russian, Ukrainian…), keep the number in it even if the English "one"
  leaves it out.
- **Quotes and apostrophes:** use your language's typographic quotes („…“, «…»). A straight
  apostrophe must be written `\'`; Weblate warns when one is not.
- **Dates:** `dates_locale` is your language's tag (`de`, `pt-BR`); the `dates_*` patterns say
  how your language writes "3 Dec" and "Thu 3 Dec" (`d`, `MMM`, `EEE`, `yyyy`; keep the letters,
  change the order and punctuation). A word of your own goes in single quotes, escaped:
  Portuguese `d \'de\' MMM` reads "3 de dez.", Russian `d MMM yyyy \'г.\'` "3 дек. 2026 г.".
  Only Latin letters need the quotes: Chinese `yyyy年M月d日` reads "2026年12月3日" as it is.
- **German** uses "du", as Android itself does. Its glossary of settled terms
  (Gerät, Knoten, Hauptrouter, vorgemerkt, Übersicht…) is the existing `values-de/` text:
  search it on Weblate before coining a new word.
- **Spanish** (`values-es/`, which every Spanish-speaking phone falls back to) uses "tú" and
  neutral words that read right in Spain and Latin America ("teléfono", not "móvil" or
  "celular"). Settled terms (dispositivo, nodo, router principal, pendiente, concesión, Panel…)
  are the existing `values-es/` text. A regional variant (`values-es-rMX/`) only needs the
  strings that differ.
- **Brazilian Portuguese** (`values-pt-rBR/`) uses "você" and Brazil's words (celular, tela,
  arquivo, senha, excluir, salvar). Settled terms (roteador, dispositivo, nó, pendente,
  concessão, Painel…) are the existing `values-pt-rBR/` text. European Portuguese would be its
  own `values-pt/`.
- **Russian** (`values-ru/`) uses «вы», as Android does, the infinitive on buttons
  (Сохранить, Применить), «ёлочки» and ё. Settled terms (роутер, устройство, узел, главный
  роутер, в очереди, аренда, межсетевой экран, Обзор…) are the existing `values-ru/` text.
  Size and rate units stay Latin (MB, Mbit/s), as the numbers the app formats next to them do;
  time units are Russian (с, мин, ч, дн.).
- **Simplified Chinese** (`values-zh-rCN/`, which Android also uses for Singapore) is mainland
  Chinese: full-width punctuation (，。：；？！、 and “…”), "你" only where a sentence needs a
  pronoun, and one space between Chinese and Latin letters or numbers ("SSH 密钥", "5 分钟"),
  but none inside a date ("12月3日"). Plurals have the "other" form only. Settled terms (路由器,
  主路由器, 节点, 设备, 暂存, 租约, 防火墙, 概览…) are the existing `values-zh-rCN/` text, and
  follow LuCI's Chinese where it has a word. Size and rate units stay Latin; time units are
  Chinese (秒, 分钟, 小时, 天). Traditional Chinese would be its own `values-zh-rTW/`.
- **Indonesian** lives in `values-in/`: Android still names the folder with Indonesian's old
  code, while `dates_locale` is the current `id`. It uses "Anda" as Android does, only where a
  sentence needs a pronoun, the base verb on buttons (Simpan, Terapkan) and the me- verb for
  progress (Menerapkan…). Plurals have the "other" form only, and nouns after a number stay
  singular. The English networking words Indonesian admins use stay English (gateway,
  firewall, port forwarding, node, backhaul); settled terms (perangkat, router utama,
  diantrekan, sewa, antarmuka, Dasbor…) are the existing `values-in/` text. Size and rate
  units stay Latin; time units are Indonesian (dtk, mnt, jam, hr).
- **Italian** (`values-it/`) uses "tu" and the imperative on buttons (Salva, Applica), as
  Android does, «caporali» quotes, and the escaped straight apostrophe (`l\'app`) for every
  elision. The app is always "app", so "Applicazione in corso…" can only mean applying.
  No article sits right before a placeholder ("il router %1$s", not "il %1$s"), because the
  article depends on the word that fills it. Plurals have one, many and other, and `many` is
  the same text as `other`: the app writes counts in digits, which take no "di". Settled
  terms (dispositivo, nodo, router principale, Prepara, in sospeso, lease, Diario delle
  modifiche…) are the existing `values-it/` text.

What a translation leaves untranslated shows in English. That is safe, but a language is only
called complete once it has every string (see below).

## How a language reaches the app

Nothing in the build needs changing for a new language:

- `app/build.gradle.kts` lists every `values-<lang>/` folder that has a `strings.xml` as a
  shipped language. Library text (Material, AndroidX) ships for those languages only.
- Android 13 and later offer the app's own language under Settings › Apps › WrtPulse ›
  Language, from the same folders (`generateLocaleConfig`; `res/resources.properties` names
  English as the default).
- `TranslationParityTest` checks every translation against the English: each name exists in
  English and in the file of the same name, placeholders and `backtick` text match, plurals are
  well-formed, and the date patterns work. Languages in its `COMPLETE` set (German, Spanish,
  Brazilian Portuguese, Russian, Simplified Chinese, Indonesian and Italian so far) must also have every string. Add a language there
  once it is finished.
- Lint's `MissingTranslation` is a warning, not an error, so a partial language does not block a
  release.
- The bundled fonts (Instrument Sans, Red Hat Mono) are Latin only. Cyrillic, Greek or CJK
  letters come from the phone's own font, letter by letter, so such a language looks slightly
  different from English but loses nothing.

Debug builds include the pseudo-locales `en-XA` (longer, accented text) and `ar-XB` (right to
left). Pick one under Developer options › Languages to see any text still hard-coded, and rows
that break on longer words.

## Setting up Weblate (the maintainer, once)

The project is <https://hosted.weblate.org/projects/wrtpulse/>, on Hosted Weblate's Libre
plan, which is free for libre projects (the repository is MIT and public). Each string file is
one component, imported "From GitHub" through the Weblate GitHub app, with these settings:

| Setting | Value |
|---|---|
| Version control system | GitHub (via Weblate GitHub app), "Create merge requests" on |
| Source code repository | `https://github.com/iamvivekkaushik/WrtPulse.git` (the first component); `weblate://wrtpulse/common` (the others) |
| Repository branch | `master` |
| Repository push URL, push branch | empty: Weblate pushes a branch and opens a pull request |
| Merge pull requests automatically | off: no CI tests a pull request, so run `TranslationParityTest` before merging |
| File format | Android String Resource |
| File mask | `app/src/main/res/values-*/strings_network.xml` (and so on) |
| Monolingual base language file | `app/src/main/res/values/strings_network.xml` |
| Edit base file | off: English changes only in the code |
| Template for new translations | empty |
| Language code style | the format's default, Android style (`pt-rBR`) |
| Adding new translation | Contact maintainers: any `values-xx/` folder shows in Android's language picker, however little of it is translated |

Weblate's file scan lists the `strings*.xml` files but not `widget.xml`; the Widget component
is set up with "Specify configuration manually".

The components, one per file in `app/src/main/res/values/`:

| Component | File | What it holds |
|---|---|---|
| Common | `strings.xml` | shared words, the bottom tabs, the app shell, connection errors, date patterns |
| Dashboard | `strings_dashboard.xml` | the Dashboard |
| Network | `strings_network.xml` | Mesh, LAN, WAN, DNS, firewall, UPnP, WireGuard, DDNS, SQM, add node, ad-blocking |
| Wi-Fi | `strings_wifi.xml` | Wireless, guest and IoT networks, Wi-Fi sharing, country |
| Clients | `strings_clients.xml` | Clients, package installs, pause, usage |
| System | `strings_system.xml` | the System screens, the journal, About, alerts |
| Routers | `strings_onboarding.xml` | the router list, onboarding, host keys |
| Terminal | `strings_terminal.xml` | the Terminal and snippets |
| Widget | `widget.xml` | the home-screen widget |

The GitHub app also tells Weblate when new English strings land on `master`, so no webhook is
needed. Add-on: "Squash Git commits", per language (one commit per language per pull request).
The old "Customize XML output" add-on is obsolete; the file format's own parameters replace
it, and their defaults match these files.

The first `values-de/`, `values-es/`, `values-pt-rBR/`, `values-ru/`, `values-zh-rCN/`, `values-in/` and `values-it/` were drafted by an AI model (Claude)
to a fixed glossary and checked by `TranslationParityTest`. A native speaker's review on Weblate is welcome.
