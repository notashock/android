//! Which site to try first: a small self-learning score per site, built from what happened the last times the app
//! opened a title there.
//!
//! Every attempt ends in an [`Outcome`]: a stream really played (and how long the page took to bring it), or none came
//! within the time limit, or it would not play. Each site keeps four numbers: decayed successes, decayed failures, an average time-to-video and its
//! run of failures in a row. The score is
//!
//! ```text
//! score = reliability × speed × penalty + exploration
//! reliability = (ok + 1) / (ok + fail + 2)              Laplace-smoothed success rate: a new site starts at 0.5
//! speed       = 0.6 + 0.4 × e^(−avg_ms / 15000)          a site that takes 3 s beats one that takes 30 s
//! penalty     = 0.6 ^ fails_in_a_row × (0.5 if it failed in the last 30 min)
//! exploration = 0.15 × √(ln(N + 1) / (n + 1))            UCB1: sites with few tries get a chance now and then
//! ```
//!
//! Old results fade: before a new result is added, `ok` and `fail` are multiplied by ½^(days since the last result
//! / 14), so a site that broke last month and works again climbs back within a few tries, and a site that was good
//! but died sinks after a couple of failures. That decay plus the exploration term is the "self-learning" part: the
//! order follows how the sites behave now, not how they behaved once.

use serde::{Deserialize, Serialize};
use std::collections::HashMap;

/// Results lose half their weight in this many seconds (14 days).
pub const HALF_LIFE_SECS: f64 = 14.0 * 86_400.0;
/// A failure this recent (30 min) halves the score: don't send the user straight back to a site that just failed.
pub const COOLDOWN_SECS: u64 = 30 * 60;

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Outcome {
    /// A stream really played ([`crate::engine::PROVEN`]); the page took this many milliseconds to bring it.
    Worked(u64),
    /// No video within the time limit (or the page never loaded).
    Failed,
    /// The user gave up on the page before the time limit: counts as half a failure.
    Abandoned,
    /// Another site was faster (this one took at least this many milliseconds): only its time counts, not its record.
    Outrun(u64),
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
pub struct SiteStats {
    pub ok: f64,
    pub fail: f64,
    /// Average milliseconds to a video over the successes (exponential moving average).
    pub avg_ms: f64,
    pub fails_in_a_row: u32,
    /// Unix seconds of the last result and of the last failure (0 = never).
    pub last: u64,
    pub last_fail: u64,
}

impl SiteStats {
    fn decay(&mut self, now: u64) {
        if self.last > 0 && now > self.last {
            let k = 0.5f64.powf((now - self.last) as f64 / HALF_LIFE_SECS);
            self.ok *= k;
            self.fail *= k;
        }
    }

    pub fn tries(&self) -> f64 {
        self.ok + self.fail
    }

    /// Smoothed success rate, 0..1.
    pub fn reliability(&self) -> f64 {
        (self.ok + 1.0) / (self.ok + self.fail + 2.0)
    }
}

/// All sites' stats, saved as JSON next to the prefs.
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Ranker {
    pub sites: HashMap<String, SiteStats>,
}

#[derive(Clone, Debug, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Score {
    pub score: f64,
    /// Success rate in percent, for the site cards; None before the first result.
    pub rate: Option<u32>,
    pub avg_ms: Option<u64>,
    pub tries: f64,
}

impl Ranker {
    pub fn from_json(text: &str) -> Ranker {
        serde_json::from_str(text).unwrap_or_default()
    }

    pub fn to_json(&self) -> String {
        serde_json::to_string(self).unwrap_or_else(|_| "{}".into())
    }

    pub fn record(&mut self, site: &str, outcome: Outcome, now: u64) {
        if site.is_empty() {
            return;
        }
        let s = self.sites.entry(site.to_string()).or_default();
        s.decay(now);
        match outcome {
            Outcome::Worked(ms) => {
                let ms = ms as f64;
                s.avg_ms = if s.ok < 0.5 { ms } else { 0.7 * s.avg_ms + 0.3 * ms };
                s.ok += 1.0;
                s.fails_in_a_row = 0;
            }
            Outcome::Outrun(ms) => {
                s.avg_ms = if s.avg_ms <= 0.0 { ms as f64 } else { 0.7 * s.avg_ms + 0.3 * ms as f64 };
            }
            Outcome::Failed | Outcome::Abandoned => {
                s.fail += if outcome == Outcome::Failed { 1.0 } else { 0.5 };
                s.fails_in_a_row += 1;
                s.last_fail = now;
            }
        }
        s.last = now;
    }

    /// How long this site usually takes to a stream, 0 when not known.
    pub fn usual_ms(&self, site: &str) -> f64 {
        self.sites.get(site).map_or(0.0, |s| s.avg_ms)
    }

    pub fn score(&self, site: &str, now: u64) -> Score {
        let total: f64 = self.sites.values().map(|s| decayed(s, now).tries()).sum();
        let Some(raw) = self.sites.get(site) else {
            return Score { score: 0.5 * 0.8 + explore(total, 0.0), rate: None, avg_ms: None, tries: 0.0 };
        };
        let s = decayed(raw, now);
        let speed = if s.ok > 0.0 { 0.6 + 0.4 * (-s.avg_ms / 15_000.0).exp() } else { 0.8 };
        let mut penalty = 0.6f64.powi(s.fails_in_a_row.min(6) as i32);
        if s.last_fail > 0 && now.saturating_sub(s.last_fail) < COOLDOWN_SECS {
            penalty *= 0.5;
        }
        Score {
            score: s.reliability() * speed * penalty + explore(total, s.tries()),
            rate: (s.tries() >= 0.5).then(|| (s.ok / s.tries() * 100.0).round() as u32),
            avg_ms: (s.ok > 0.0).then_some(s.avg_ms as u64),
            tries: s.tries(),
        }
    }

    /// The given sites, best first (ties keep their given order).
    pub fn rank<'a>(&self, sites: &[&'a str], now: u64) -> Vec<&'a str> {
        let mut v: Vec<(usize, f64, &str)> = sites.iter().enumerate().map(|(i, s)| (i, self.score(s, now).score, *s)).collect();
        v.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal).then(a.0.cmp(&b.0)));
        v.into_iter().map(|x| x.2).collect()
    }
}

fn decayed(s: &SiteStats, now: u64) -> SiteStats {
    let mut c = s.clone();
    c.decay(now);
    c
}

fn explore(total: f64, n: f64) -> f64 {
    0.15 * ((total + 1.0).ln() / (n + 1.0)).sqrt()
}

#[cfg(test)]
mod tests {
    use super::*;
    const DAY: u64 = 86_400;
    const T0: u64 = 1_800_000_000;

    #[test]
    fn working_sites_rise_failing_sites_sink() {
        let mut r = Ranker::default();
        for i in 0..5 {
            r.record("good", Outcome::Worked(3_000), T0 + i);
            r.record("bad", Outcome::Failed, T0 + i);
        }
        assert_eq!(r.rank(&["bad", "good"], T0 + DAY), vec!["good", "bad"]);
        assert!(r.score("good", T0 + DAY).rate == Some(100));
        assert!(r.score("bad", T0 + DAY).rate == Some(0));
    }

    #[test]
    fn faster_site_wins_at_equal_reliability() {
        let mut r = Ranker::default();
        for i in 0..4 {
            r.record("fast", Outcome::Worked(2_000), T0 + i);
            r.record("slow", Outcome::Worked(40_000), T0 + i);
        }
        assert_eq!(r.rank(&["slow", "fast"], T0 + DAY), vec!["fast", "slow"]);
    }

    #[test]
    fn a_fresh_failure_drops_a_good_site_for_a_while() {
        let mut r = Ranker::default();
        for i in 0..3 {
            r.record("a", Outcome::Worked(5_000), T0 + i);
            r.record("b", Outcome::Worked(5_000), T0 + i);
        }
        r.record("a", Outcome::Failed, T0 + 100);
        assert_eq!(r.rank(&["a", "b"], T0 + 200), vec!["b", "a"]);
    }

    #[test]
    fn old_results_fade_so_a_fixed_site_recovers() {
        let mut r = Ranker::default();
        for i in 0..6 {
            r.record("site", Outcome::Failed, T0 + i);
        }
        let before = r.score("site", T0 + DAY).score;
        // two months later it works twice
        r.record("site", Outcome::Worked(4_000), T0 + 60 * DAY);
        r.record("site", Outcome::Worked(4_000), T0 + 60 * DAY + 10);
        let after = r.score("site", T0 + 60 * DAY + 20);
        assert!(after.score > before * 2.0, "{} vs {before}", after.score);
        assert!(after.rate.unwrap() > 80);
    }

    #[test]
    fn untried_sites_get_explored() {
        let mut r = Ranker::default();
        for i in 0..20 {
            r.record("meh", Outcome::Worked(20_000), T0 + i);
            r.record("meh", Outcome::Failed, T0 + i);
        }
        // a 50 % site loses to one never tried, thanks to the exploration bonus
        assert_eq!(r.rank(&["meh", "new"], T0 + 100), vec!["new", "meh"]);
    }

    #[test]
    fn abandoning_counts_half() {
        let mut r = Ranker::default();
        r.record("s", Outcome::Abandoned, T0);
        assert_eq!(r.sites["s"].fail, 0.5);
        let back = Ranker::from_json(&r.to_json());
        assert_eq!(back.sites["s"], r.sites["s"]);
    }

    #[test]
    fn being_outrun_costs_time_not_reputation() {
        let mut r = Ranker::default();
        r.record("s", Outcome::Worked(4_000), T0);
        r.record("s", Outcome::Outrun(14_000), T0 + 1);
        assert_eq!(r.sites["s"].fail, 0.0);
        assert_eq!(r.sites["s"].fails_in_a_row, 0);
        assert_eq!(r.usual_ms("s"), 7_000.0);
        assert_eq!(r.usual_ms("other"), 0.0);
    }
}
