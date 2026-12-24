//! A recursive descent over + - * / ^ mod, unary minus, brackets, postfix % and a few functions.

use std::f64::consts::{E, PI};
use std::sync::LazyLock;

use regex::Regex;

static OF: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(.+?)\s*(?:%|percent)\s+of\s+(.+)$").expect("a pattern written here"));

/// A sum as typed, or None when the text isn't one. A lone number is not a sum.
pub fn arithmetic(text: &str) -> Option<f64> {
    let text = text.trim();
    let text = text.strip_suffix('=').unwrap_or(text).trim();
    if text.is_empty() || text.len() > 400 {
        return None;
    }
    // "18% of 2450", "15 percent of 80".
    if let Some(of) = OF.captures(text) {
        let part = |at: usize| arithmetic(&of[at]).or_else(|| number_of(&of[at]));
        return Some(part(1)? / 100.0 * part(2)?);
    }
    let tokens = tokenize(text)?;
    let has_work = tokens.iter().any(|t| !matches!(t, Token::Num(_) | Token::Op('(' | ')')));
    // "-5" alone is a number, not a sum.
    if !has_work || matches!(tokens.as_slice(), [Token::Op('-'), Token::Num(_)]) {
        return None;
    }
    let mut sum = Sum { tokens: &tokens };
    let value = sum.sum()?.value;
    (sum.tokens.is_empty() && value.is_finite()).then_some(value)
}

/// "-1,200.5" and the like, commas dropped.
pub(super) fn number_of(text: &str) -> Option<f64> {
    let plain = text.trim().replace(',', "");
    let digits = plain.strip_prefix('-').unwrap_or(&plain);
    (digits.contains(|c: char| c.is_ascii_digit()) && digits.chars().all(|c| c.is_ascii_digit() || c == '.')).then(|| plain.parse().ok())?
}

#[derive(Clone, Copy, Debug)]
enum Token {
    Num(f64),
    /// `m` is mod.
    Op(char),
    Const(f64),
    Func(fn(f64) -> f64),
}

fn word(text: &str) -> Option<Token> {
    Some(match text {
        "x" => Token::Op('*'),
        "mod" => Token::Op('m'),
        "pi" => Token::Const(PI),
        "e" => Token::Const(E),
        "sqrt" => Token::Func(f64::sqrt),
        "abs" => Token::Func(f64::abs),
        "round" => Token::Func(|x| (x + 0.5).floor()),
        "floor" => Token::Func(f64::floor),
        "ceil" => Token::Func(f64::ceil),
        "ln" => Token::Func(f64::ln),
        "log" => Token::Func(f64::log10),
        "sin" => Token::Func(f64::sin),
        "cos" => Token::Func(f64::cos),
        "tan" => Token::Func(f64::tan),
        _ => return None,
    })
}

fn tokenize(text: &str) -> Option<Vec<Token>> {
    let mut out = Vec::new();
    let mut rest = text;
    while let Some(c) = rest.chars().next() {
        let mut taken = c.len_utf8();
        match c {
            ' ' => {}
            '0'..='9' | '.' => {
                let (number, len) = read_number(rest)?;
                out.push(Token::Num(number));
                taken = len;
            }
            '+' | '-' | '*' | '/' | '^' | '%' | '(' | ')' => out.push(Token::Op(c)),
            '×' | '✕' => out.push(Token::Op('*')),
            '÷' => out.push(Token::Op('/')),
            '−' => out.push(Token::Op('-')),
            'a'..='z' | 'A'..='Z' => {
                taken = rest.find(|c: char| !c.is_ascii_alphabetic()).unwrap_or(rest.len());
                out.push(word(&rest[..taken].to_ascii_lowercase())?);
            }
            _ => return None,
        }
        rest = &rest[taken..];
    }
    Some(out)
}

/// The number at the start of `text` and its length. Commas only group thousands: "1,5" is no number here.
fn read_number(text: &str) -> Option<(f64, usize)> {
    static NUMBER: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"(?i)^([0-9][0-9,_]*(?:\.[0-9]*)?|\.[0-9]+)(?:e[+-]?[0-9]+)?").expect("a pattern written here"));
    static GROUPED: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^[0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]*)?$").expect("a pattern written here"));
    let found = NUMBER.captures(text)?;
    let (whole, digits) = (&found[0], &found[1]);
    if digits.contains(',') && !GROUPED.is_match(digits) {
        return None;
    }
    Some((whole.replace([',', '_'], "").parse().ok()?, whole.len()))
}

#[derive(Clone, Copy)]
struct Value {
    value: f64,
    /// Written with a %, so "200 + 10%" is 220, as a calculator has it.
    percent: bool,
}

struct Sum<'a> {
    tokens: &'a [Token],
}

impl Sum<'_> {
    /// Takes the next token when it is one of `ops`.
    fn op(&mut self, ops: &[char]) -> Option<char> {
        match self.tokens.split_first() {
            Some((Token::Op(op), rest)) if ops.contains(op) => {
                self.tokens = rest;
                Some(*op)
            }
            _ => None,
        }
    }

    fn sum(&mut self) -> Option<Value> {
        let mut left = self.product()?;
        while let Some(op) = self.op(&['+', '-']) {
            let right = self.product()?;
            let by = if right.percent { left.value * right.value } else { right.value };
            left = plain(if op == '+' { left.value + by } else { left.value - by });
        }
        Some(left)
    }

    fn product(&mut self) -> Option<Value> {
        let mut left = self.unary()?;
        while let Some(op) = self.op(&['*', '/', 'm']) {
            let right = self.unary()?.value;
            left = plain(match op {
                '*' => left.value * right,
                '/' => left.value / right,
                _ => left.value % right,
            });
        }
        Some(left)
    }

    fn unary(&mut self) -> Option<Value> {
        match self.op(&['-', '+']) {
            Some('-') => self.unary().map(|v| Value { value: -v.value, ..v }),
            Some(_) => self.unary(),
            None => self.power(),
        }
    }

    fn power(&mut self) -> Option<Value> {
        let base = self.postfix()?;
        if self.op(&['^']).is_none() {
            return Some(base);
        }
        Some(plain(base.value.powf(self.unary()?.value)))
    }

    fn postfix(&mut self) -> Option<Value> {
        let base = self.primary()?;
        Some(if self.op(&['%']).is_some() { Value { value: base / 100.0, percent: true } } else { plain(base) })
    }

    fn primary(&mut self) -> Option<f64> {
        let (first, rest) = self.tokens.split_first()?;
        self.tokens = rest;
        match first {
            Token::Num(value) | Token::Const(value) => Some(*value),
            Token::Func(run) => Some(run(self.unary()?.value)),
            Token::Op('(') => {
                let inner = self.sum()?.value;
                self.op(&[')']).map(|_| inner)
            }
            Token::Op(_) => None,
        }
    }
}

fn plain(value: f64) -> Value {
    Value { value, percent: false }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sums_functions_and_percents() {
        for (text, value) in [
            ("2+2", 4.0),
            ("(12+7)*3", 57.0),
            ("2^10", 1024.0),
            ("10 / 4", 2.5),
            ("-3 * -2", 6.0),
            ("7 mod 3", 1.0),
            ("3 x 4", 12.0),
            ("1,000 + 1", 1001.0),
            ("1.5e3 ÷ 3", 500.0),
            ("sqrt(16)", 4.0),
            ("round(2.6)", 3.0),
            ("pi * 2", 2.0 * PI),
            ("18% of 2450", 441.0),
            ("200 + 10%", 220.0),
            ("200 - 25%", 150.0),
        ] {
            let got = arithmetic(text).unwrap_or(f64::NAN);
            assert!((got - value).abs() < 1e-9, "{text}: {got}");
        }
    }

    #[test]
    fn not_a_sum() {
        for text in ["5", "-5", "hello", "mod", "1/0", "2 +", "(1+2", "instagram", "", "1,5 + 1", "2..3 + 1"] {
            assert_eq!(arithmetic(text), None, "{text}");
        }
    }
}
