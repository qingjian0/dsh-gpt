//! Bounded, metadata-only event buffer ported from diagnostics/EventBuffer.kt.

use std::collections::VecDeque;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Event {
    pub sequence: u64,
    pub rule_id: String,
    pub class_name: String,
    pub method_name: String,
    pub signature: String,
    pub elapsed_nanos: u64,
    pub error_type: Option<String>,
}

pub struct EventBuffer {
    capacity: usize,
    sequence: AtomicU64,
    events: Mutex<VecDeque<Event>>,
}

impl EventBuffer {
    pub fn new(capacity: usize) -> Result<Self, &'static str> {
        if !(10..=1_000).contains(&capacity) {
            return Err("capacity must be in 10..=1000");
        }
        Ok(Self {
            capacity,
            sequence: AtomicU64::new(0),
            events: Mutex::new(VecDeque::with_capacity(capacity)),
        })
    }

    pub fn capacity(&self) -> usize {
        self.capacity
    }

    pub fn len(&self) -> usize {
        self.events.lock().unwrap_or_else(|e| e.into_inner()).len()
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    pub fn record(
        &self,
        rule_id: &str,
        class_name: &str,
        method_name: &str,
        signature: &str,
        elapsed_nanos: u64,
        error_type: Option<&str>,
    ) -> u64 {
        let sequence = self.sequence.fetch_add(1, Ordering::Relaxed).wrapping_add(1);
        self.append(Event {
            sequence,
            rule_id: rule_id.to_owned(),
            class_name: class_name.to_owned(),
            method_name: method_name.to_owned(),
            signature: take_chars(signature, 256),
            elapsed_nanos,
            error_type: error_type.map(|value| take_chars(value, 120)),
        });
        sequence
    }

    /// Store only a class name and fixed watcher signature, never Class/ClassLoader objects.
    pub fn record_class_loaded(&self, class_name: &str, elapsed_nanos: u64) -> Option<u64> {
        if !class_name.starts_with("com.openai.") || class_name.chars().count() > 240 {
            return None;
        }
        let sequence = self.sequence.fetch_add(1, Ordering::Relaxed).wrapping_add(1);
        self.append(Event {
            sequence,
            rule_id: "system.classloader".to_owned(),
            class_name: class_name.to_owned(),
            method_name: "loadClass".to_owned(),
            signature: "ClassLoader.loadClass(String,boolean)".to_owned(),
            elapsed_nanos,
            error_type: None,
        });
        Some(sequence)
    }

    pub fn snapshot(&self) -> Vec<Event> {
        self.events.lock().unwrap_or_else(|e| e.into_inner()).iter().cloned().collect()
    }

    fn append(&self, event: Event) {
        let mut events = self.events.lock().unwrap_or_else(|e| e.into_inner());
        if events.len() >= self.capacity {
            events.pop_front();
        }
        events.push_back(event);
    }
}

fn take_chars(value: &str, max: usize) -> String {
    value.chars().take(max).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;
    use std::sync::Arc;
    use std::thread;

    #[test]
    fn capacity_is_bounded() {
        assert!(EventBuffer::new(9).is_err());
        assert!(EventBuffer::new(1_001).is_err());
        assert_eq!(EventBuffer::new(10).unwrap().capacity(), 10);
        assert_eq!(EventBuffer::new(1_000).unwrap().capacity(), 1_000);
    }

    #[test]
    fn evicts_oldest_and_preserves_append_order() {
        let buffer = EventBuffer::new(10).unwrap();
        for index in 0..12 {
            buffer.record("r", "com.openai.Test", "call", "sig", index, None);
        }
        let events = buffer.snapshot();
        assert_eq!(events.len(), 10);
        assert_eq!(events.first().unwrap().sequence, 3);
        assert_eq!(events.last().unwrap().sequence, 12);
    }

    #[test]
    fn class_load_filter_matches_kotlin_contract() {
        let buffer = EventBuffer::new(10).unwrap();
        assert_eq!(buffer.record_class_loaded("java.lang.String", 1), None);
        assert_eq!(buffer.record_class_loaded(&format!("com.openai.{}", "X".repeat(240)), 1), None);
        assert_eq!(buffer.record_class_loaded("com.openai.Chat", 7), Some(1));
        let event = buffer.snapshot().pop().unwrap();
        assert_eq!(event.rule_id, "system.classloader");
        assert_eq!(event.method_name, "loadClass");
        assert_eq!(event.elapsed_nanos, 7);
    }

    #[test]
    fn metadata_fields_are_truncated() {
        let buffer = EventBuffer::new(10).unwrap();
        buffer.record("r", "com.openai.Test", "call", &"s".repeat(300), 0, Some(&"E".repeat(130)));
        let event = buffer.snapshot().pop().unwrap();
        assert_eq!(event.signature.chars().count(), 256);
        assert_eq!(event.error_type.unwrap().chars().count(), 120);
    }

    #[test]
    fn concurrent_writers_keep_unique_sequences_and_capacity() {
        let buffer = Arc::new(EventBuffer::new(200).unwrap());
        let mut workers = Vec::new();
        for worker in 0..4 {
            let buffer = Arc::clone(&buffer);
            workers.push(thread::spawn(move || {
                for item in 0..50 {
                    buffer.record("r", "com.openai.Test", "call", "sig", worker * 50 + item, None);
                }
            }));
        }
        for worker in workers {
            worker.join().unwrap();
        }
        let events = buffer.snapshot();
        assert_eq!(events.len(), 200);
        let unique: HashSet<u64> = events.iter().map(|event| event.sequence).collect();
        assert_eq!(unique.len(), 200);
    }
}
