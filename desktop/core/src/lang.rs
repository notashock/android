//! Which language an audio track, a site's button or a server is in (port of `Lang.java`). Streams tag their tracks
//! ("hin", "en-US") or only name them ("Hindi 5.1"); most servers hold one track and say its language on their button.

/// Two letters, every three-letter code, the English name(s), the language's own name(s).
const TABLE: &[(&str, &str, &str)] = &[
    ("en", "eng", "english"),
    ("hi", "hin", "hindi|हिन्दी|हिंदी"),
    ("ta", "tam", "tamil|தமிழ்"),
    ("te", "tel", "telugu|తెలుగు"),
    ("ml", "mal", "malayalam|മലയാളം"),
    ("kn", "kan", "kannada|ಕನ್ನಡ"),
    ("bn", "ben", "bengali|bangla|বাংলা"),
    ("mr", "mar", "marathi|मराठी"),
    ("gu", "guj", "gujarati|ગુજરાતી"),
    ("pa", "pan", "punjabi|ਪੰਜਾਬੀ"),
    ("ur", "urd", "urdu|اردو"),
    ("es", "spa", "spanish|español|castellano|latino"),
    ("pt", "por", "portuguese|português|brazilian"),
    ("fr", "fra fre", "french|français"),
    ("de", "deu ger", "german|deutsch"),
    ("it", "ita", "italian|italiano"),
    ("nl", "nld dut", "dutch|nederlands|flemish"),
    ("ru", "rus", "russian|русский"),
    ("uk", "ukr", "ukrainian|українська"),
    ("pl", "pol", "polish|polski"),
    ("cs", "ces cze", "czech|čeština"),
    ("ro", "ron rum", "romanian|română"),
    ("hu", "hun", "hungarian|magyar"),
    ("el", "ell gre", "greek|ελληνικά"),
    ("sv", "swe", "swedish|svenska"),
    ("da", "dan", "danish|dansk"),
    ("no", "nor nob", "norwegian|norsk"),
    ("fi", "fin", "finnish|suomi"),
    ("tr", "tur", "turkish|türkçe"),
    ("ar", "ara", "arabic|العربية"),
    ("he", "heb", "hebrew|עברית"),
    ("fa", "fas per", "persian|farsi|فارسی"),
    ("id", "ind", "indonesian|bahasa indonesia"),
    ("ms", "msa may", "malay|bahasa melayu"),
    ("tl", "tgl fil", "tagalog|filipino"),
    ("vi", "vie", "vietnamese|tiếng việt"),
    ("th", "tha", "thai|ไทย"),
    ("si", "sin", "sinhala"),
    ("bg", "bul", "bulgarian"),
    ("hr", "hrv", "croatian"),
    ("sr", "srp", "serbian"),
    ("sk", "slk slo", "slovak"),
    ("sl", "slv", "slovenian"),
    ("et", "est", "estonian"),
    ("lv", "lav", "latvian"),
    ("lt", "lit", "lithuanian"),
    ("ja", "jpn", "japanese|日本語"),
    ("ko", "kor", "korean|한국어"),
    ("zh", "zho chi cmn yue", "chinese|mandarin|cantonese|中文"),
];

/// A track's tag as two letters: "hin", "hi-IN" and "HI" are "hi"; "" when it says nothing ("und").
pub fn code(tag: &str) -> String {
    let t = tag.trim().split(['-', '_']).next().unwrap_or("").to_ascii_lowercase();
    if let Some((c, ..)) = TABLE.iter().find(|(_, three, _)| three.split(' ').any(|x| x == t)) {
        return c.to_string();
    }
    // some write the whole name
    if let Some((c, ..)) = TABLE.iter().find(|(.., n)| n.split('|').any(|x| x == t)) {
        return c.to_string();
    }
    match t.as_str() {
        "in" => "id".into(),
        "iw" => "he".into(),
        "und" | "mul" | "mis" | "zxx" | "qaa" => String::new(),
        _ if matches!(t.len(), 2 | 3) && t.bytes().all(|b| b.is_ascii_lowercase()) => t,
        _ => String::new(),
    }
}

/// The language's English name ("eng" and "en" are "English"); "" when it is not known.
pub fn name(tag: &str) -> String {
    let n = names(&code(tag)).first().copied().unwrap_or("");
    n.chars().take(1).flat_map(char::to_uppercase).chain(n.chars().skip(1)).collect()
}

/// A track's language as two letters: its tag says it, or else its name.
pub fn of_track(tag: &str, title: &str) -> Option<String> {
    let c = code(tag);
    if !c.is_empty() {
        return Some(c);
    }
    TABLE.iter().find(|(c, ..)| named(title, c)).map(|(c, ..)| c.to_string())
}

/// How a site may write this language, lower-cased: its names, English and its own.
pub fn names(code: &str) -> Vec<&'static str> {
    TABLE.iter().find(|(c, ..)| *c == code).map(|(.., n)| n.split('|').collect()).unwrap_or_default()
}

/// The tags mpv may meet for this language (`--alang`).
pub fn tags(code: &str) -> Vec<&str> {
    let three = TABLE.iter().find(|(c, ..)| *c == code).map(|(_, t, _)| *t).unwrap_or("");
    std::iter::once(code).chain(three.split(' ')).filter(|t| !t.is_empty()).collect()
}

/// How a site may shorten this language, in capitals: "HIN". In small letters such a word can be anything.
pub fn short(code: &str) -> Vec<String> {
    TABLE.iter().find(|(c, ..)| *c == code).map(|(_, three, _)| three.split(' ').map(str::to_uppercase).collect()).unwrap_or_default()
}

/// This label names the language ("Hindi 5.1", "Server 3 (Tamil)", "HIN 1080p").
pub fn named(label: &str, code: &str) -> bool {
    if label.split(|c: char| !c.is_alphanumeric()).any(|w| short(code).iter().any(|s| s == w)) {
        return true;
    }
    let l = label.to_lowercase();
    names(code).iter().any(|n| {
        l.match_indices(n).any(|(at, _)| {
            let edge = |c: Option<char>| c.is_none_or(|c| !c.is_alphabetic());
            edge(l[..at].chars().next_back()) && edge(l[at + n.len()..].chars().next())
        })
    })
}

fn attribute<'a>(text: &'a str, name: &str) -> Option<&'a str> {
    let from = text.find(&format!("{name}=\""))? + name.len() + 2;
    text[from..].split('"').next()
}

/// The audio languages a playlist says it has (an HLS master, a DASH manifest); empty when it does not say.
pub fn of_playlist(text: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut add = |tag: &str, name: &str| {
        let c = code(tag);
        let found: Vec<String> = if !c.is_empty() { vec![c] } else { TABLE.iter().filter(|(c, ..)| named(name, c)).map(|(c, ..)| c.to_string()).collect() };
        for c in found {
            if !out.contains(&c) {
                out.push(c);
            }
        }
    };
    for line in text.lines().filter(|l| l.starts_with("#EXT-X-MEDIA:") && l.contains("TYPE=AUDIO")) {
        add(attribute(line, "LANGUAGE").unwrap_or(""), attribute(line, "NAME").unwrap_or(""));
    }
    if text.contains("<MPD") {
        for set in text.split("<AdaptationSet").skip(1) {
            let set = set.split("</AdaptationSet>").next().unwrap_or("");
            if set.contains("=\"audio") {
                add(attribute(set.split('>').next().unwrap_or(""), "lang").unwrap_or(""), "");
            }
        }
    }
    out
}

/// Where an HLS master keeps the sound in this language, when that is a stream of its own.
pub fn sound_of(master: &str, language: &str) -> Option<String> {
    master.lines().filter(|l| l.starts_with("#EXT-X-MEDIA:") && l.contains("TYPE=AUDIO")).find(|l| {
        let c = code(attribute(l, "LANGUAGE").unwrap_or(""));
        if c.is_empty() { named(attribute(l, "NAME").unwrap_or(""), language) } else { c == language }
    }).and_then(|l| attribute(l, "URI")).map(str::to_string)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tags_become_two_letters() {
        for (tag, want) in [("hin", "hi"), ("pt-BR", "pt"), ("fre", "fr"), ("HI", "hi"), ("in", "id"), ("und", ""), ("Hindi", "hi"), ("", ""), ("English 5.1", "")] {
            assert_eq!(code(tag), want, "{tag}");
        }
        assert_eq!(tags("de"), ["de", "deu", "ger"]);
        assert_eq!((name("eng").as_str(), name("pt-BR").as_str(), name("xx").as_str()), ("English", "Portuguese", ""));
        assert_eq!((of_track("hin", ""), of_track("und", "Tamil 5.1"), of_track("", "Stereo")), (Some("hi".into()), Some("ta".into()), None));
    }

    #[test]
    fn labels_name_a_language() {
        assert!(named("Hindi 5.1", "hi") && named("Server 3 (TAMIL)", "ta") && named("हिन्दी", "hi") && named("English, Hindi", "hi"));
        assert!(named("HIN 1080p", "hi") && !named("hin", "hi") && !named("THE ITALIAN JOB", "th"));
        assert!(!named("VidCloud", "hi") && !named("Thailand", "th") && !named("Hindi", "ta") && !named("Hindi", ""));
    }

    #[test]
    fn playlists_say_their_languages() {
        let hls = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Hindi\",URI=\"h\"\n#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"eng\",NAME=\"Hindi\"\n#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"fr\",NAME=\"x\"\n";
        assert_eq!(of_playlist(hls), ["hi", "en"]);
        let dash = "<MPD><AdaptationSet contentType=\"audio\" lang=\"ta\"><R/></AdaptationSet><AdaptationSet contentType=\"video\" lang=\"en\"><R/></AdaptationSet></MPD>";
        assert_eq!(of_playlist(dash), ["ta"]);
        assert!(of_playlist("#EXTM3U\n#EXTINF:4,\n1.ts").is_empty());
    }
}
