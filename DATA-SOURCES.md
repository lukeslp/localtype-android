# Bundled data and its source

`ASSET-LICENSES.json` records the exact hash, license and notice for every
bundled data file. License texts and attribution notices are packaged under
`app/src/main/assets/licenses/`. App code is Apache-2.0; the data keeps its
separate terms.

| Data | Source and generation material |
| --- | --- |
| Chime weights and English frequency lists | The [Chime 2 model card](https://huggingface.co/lukeslp/chime) describes the bundled file and lists each earlier version. The [October model card](https://huggingface.co/lukeslp/chime-sms-2m) and [public pipeline](https://github.com/lukeslp/chime-pipeline) document the October export, licenses, inputs and historical reproduction limits. The November retrain added Tatoeba's English sentences (CC BY 2.0 FR), and the bundled Chime 2 adds 1,000,000 sentences chosen from C4 web text (ODC-BY 1.0, with the Common Crawl terms of use). A filter built from my own sent text messages chose those sentences; the messages only ranked public sentences and none of their words are in the training text. The Tatoeba and C4 steps are not in the public pipeline yet, and because the messages stay private, the C4 choice cannot be repeated exactly; `app/src/main/assets/licenses/cifg-NOTICE.txt` credits every source and `cifg-tatoeba-contributors.txt` lists the Tatoeba contributors. The app includes the pure Kotlin reader and inference code. |
| English, Spanish and Portuguese corpus priors | Numeric LTCP statistics. Notices identify the corpus sources. `model/prior.py`, `model/tokenize.py` and `model/language_build.py` provide the generation code. Spanish and Portuguese use the recorded Leipzig corpora. |
| Spanish and Portuguese word lists | FrequencyWords/OpenSubtitles, with the source revision in the asset inventory. `model/language_bundle.py` and its included helpers generate these lists. |
| French word lists | FrequencyWords/OpenSubtitles 2018, filtered by `model/french_lists.py`. Both layouts use the same lists. |
| Hebrew word lists | Pinned FrequencyWords/OpenSubtitles input; `model/hebrew_lists.py`. |
| Arabic and Persian word lists | Pinned FrequencyWords/OpenSubtitles input; Persian adds the first part of the November 1, 2026 Persian Wikipedia dump. `model/arabic_script_lists.py`. |
| Welsh, Irish, Scottish Gaelic, Galician, Māori and Navajo word lists | The November 1, 2026 Wikipedia dumps named in the inventory and asset headers; `model/small_language_lists.py`. |
| Hawaiian word lists | The Hawaiian corpus source named in the inventory, with CC0 terms; `model/small_language_lists.py`. |
| British spelling pairs | VarCon 2020.12.07, with its input digest and full notice; `model/british_spellings.py`. |
| Emoji names and inventory | Unicode and the separately licensed Chime vocabulary. `scripts/build-emoji-inventory.py` generates the Unicode inventory. |
| Top-level domains | The included MPL-2.0 Public Suffix List revision and compatibility exclusions; `scripts/build-tlds.py --check` verifies the packaged list. |
| Swipe weights | First-party LTSW numeric weights, with the recording-source and derivative notices retained. The app includes its pure Kotlin reader and inference code. The format audit checks the exact payload; it does not rerun training. |
| Word packs (`pack_medical_en.txt`, `pack_politics_en.txt`) | RxNorm Current Prescribable Content, CMS Part D Spending by Drug and MedlinePlus health topics (public domain); the U.S. Senate glossary (U.S. government work); unitedstates/congress-legislators and Wikidata (CC0). `distribution/source/packs/sources.json` pins each download by SHA-256 and `scripts/build-word-packs.py` rebuilds the packs. |
| Expand's names list (`expand_names_en.txt`) | 1,518 lowercase words that Expand never guesses from a lowercase initial: 1,475 first names, which are speaker names in SODA (CC BY 4.0) that C4 web text (ODC-BY 1.0, with the Common Crawl terms of use) writes with a capital away from the start of a sentence, cut to the words of the bundled Chime model and less 126 ordinary words taken out by hand, and 43 possessive and s forms of those names that Chime also has. `distribution/source/expand-names/sources.json` pins both source lists by SHA-256 and says how each was made, `candidates.tsv` beside it is the extract, and `scripts/build-expand-names.py --check` verifies the packaged list against the extract. The two source lists are not in the repository. |
| Reviewed vocabulary and known-word lists | The asset inventory and word-list notices distinguish original editorial rows, SCOWL material and FrequencyWords derivatives. |

The generation tools are here for inspection and need separately supplied
source data. The Android build doesn't run them, and some use NumPy. They don't
download a corpus, and they don't make the historical model training fully
reproducible. Reproducing the APK is a separate check, described in
`CONTRIBUTING.md`.

F-Droid's recipe exempts five exact data files from its binary scan: the Chime
weights, the three corpus priors and the swipe weights. The audit checks their
hashes, documented layouts and, where present, checksums. No native library or
directory is exempted.
