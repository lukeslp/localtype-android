"""Generate both French keyboards' lists from the pinned local fr_full.txt.

Run from the repository root with python -m model.french_lists < fr_full.txt.
The source is never copied into the repository. There is no corpus prior.
"""
from collections import Counter
from hashlib import sha256
from pathlib import Path
import re
import sys
import unicodedata

SOURCE = "dda23c3025fc195b3a7996af26371dcf3abd1aa2cd7218dbbb7c92a49780ab0c"
HEADER = ("# French, filtered from Hermit Dave's FrequencyWords (OpenSubtitles 2018), "
          "CC BY-SA 4.0. See licenses/wordlists-NOTICE.txt.\n")
ASSETS = Path("app/src/main/assets")
RULES = Path("engine/src/commonMain/kotlin/dev/localtype/keyboard/SuggestionWordRules.kt")
SWEARS = set("""
merde merdes merdique merdiques emmerder emmerde emmerdes emmerdé emmerdée emmerdeur
putain putains putin putes bordel bordels con cons conne connes connard connards connasse
connasses connerie conneries déconne déconner déconnes foutre fout foutez foutu foutue
foutus foutues foutant foutent foutais foutait foutrement chier chie chies chiez chié chiant
chiante chiants chiantes chieur chieuse cul culs bite bites couille couilles baiser baise baises
baisé baisée baisent baisés baisait baisons baisez salaud salauds salopard salopards saloperie
saloperies enfoiré enfoirés enfoirée enfoirées emmerdez niquer nique niqué chatte chattes
branleur branleurs branler bâtard bâtards batard batards bordélique putana fuck fucking shit
""".split())
# Keep these legitimate accent contrasts, even if the counts differ greatly.
KEEP = set("a à ou où la là du dû sur sûr des dès mur mûr mer mère cote côte côté tache tâche "
           "pêche péché jeune jeûne sale salé été".split())
# Lexical apostrophes. Productive elisions use their stem in the engine.
WHOLE = {"aujourd'hui", "quelqu'un", "presqu'île", "prud'homme", "entr'acte"}
SKIP = set("the and of you this that with for your are have not what was from they will her him "
           "just all there don't i'm it's is we my yo www http https com html srt "
           "ca tres etre deja meme apres voila trés três étre aprés déja".split())


def build(data):
    if sha256(data).hexdigest() != SOURCE:
        raise ValueError("Unexpected French frequency file")
    rules = RULES.read_text(encoding="utf-8")
    excluded = set()
    for name in ("EXCLUDED_HASHES", "EXCLUDED_HASHES_FR"):
        section = rules.split('val ' + name + ': Set<String> = """', 1)[1].split('"""', 1)[0]
        excluded.update(re.findall("[0-9a-f]{64}", section))
    counts = Counter()
    for line in data.decode("utf-8").splitlines():
        raw, amount = line.rsplit(" ", 1)
        if int(amount) < 20:
            continue
        word = unicodedata.normalize("NFC", raw.lower().replace("’", "'"))
        if word not in WHOLE and not re.fullmatch("[a-zàâäæçéèêëîïôöœùûüÿ]{2,32}|[aàôy]", word):
            continue
        if sha256(word.encode()).hexdigest() not in excluded:
            counts[word] += int(amount)
    for word, count in list(counts.items()):
        bare = "".join(c for c in unicodedata.normalize("NFD", word) if not unicodedata.combining(c))
        if bare != word and bare not in KEEP and counts[bare] * 20 < count:
            counts.pop(bare, None)
    ranked = [(w, n) for w, n in counts.most_common() if w not in SKIP][:20000]
    # The subtitle tokenizer splits these. Include them as whole spellings at the cutoff
    # weight only, without attributing a measured count to an editorial addition.
    present = {w for w, _ in ranked}
    for spelling in ("quelqu'un", "presqu'île"):
        if spelling not in present:
            ranked.append((spelling, ranked[-1][1]))
    known = sorted(set(counts) | {w for w, _ in ranked})
    for profane, name in [(False, "words_fr.txt"), (True, "words_fr_profanity.txt")]:
        rows = [f"{w}\t{n}\n" for w, n in ranked if (w in SWEARS) == profane]
        (ASSETS / name).write_text(HEADER + "".join(rows), encoding="utf-8")
    (ASSETS / "words_known_fr.txt").write_text(HEADER + "\n".join(known) + "\n", encoding="utf-8")


if __name__ == "__main__":
    build(sys.stdin.buffer.read())
