# Neural Search — Feature Development Doc

## Goal

Replace the current sort-by-open-count ranking with a small on-device neural network that scores and ranks items in the app drawer in real time, learning from your selections over time.

No new item types in this phase. The model operates purely over what the drawer already surfaces: **apps, contacts, and smart results** (calculator, currency, timezone, settings, URL, web search).

---

## 1. What Changes (and What Doesn't)

| Area                  | Current Behavior     | After Neural Search          |
| --------------------- | -------------------- | ---------------------------- |
| App ranking           | Sorted by open count | MLP score                    |
| Contact ranking       | Order from system    | MLP score                    |
| Smart results         | Fixed priority order | MLP score (optional, see §5) |
| Search/filter logic   | Unchanged            | Unchanged                    |
| Long-press actions    | Unchanged            | Unchanged                    |
| Hidden apps mode      | Unchanged            | Unchanged                    |
| Auto-launch (1 match) | Unchanged            | Unchanged                    |
| IME submit launch     | Unchanged            | Unchanged                    |

---

## 2. Unified Item Model

Every item the drawer can show gets wrapped in a common type before scoring:

```kotlin
sealed class DrawerItem {
    data class App(val packageName: String, val label: String, val isWorkProfile: Boolean)
    data class Contact(val id: Long, val name: String, val phone: String)
    data class SmartResult(val type: SmartType, val query: String, val displayText: String)
}

enum class SmartType { CALCULATOR, CURRENCY, TIMEZONE, SETTINGS, URL, WEB_SEARCH }
```

Each item maps to a `FloatArray` feature vector before being passed to the model.

---

## 3. Feature Vector

All values normalized to `[0.0, 1.0]`.

| #   | Feature              | Description                                            | Source                            |
| --- | -------------------- | ------------------------------------------------------ | --------------------------------- |
| 1   | **Query Match**      | Fuzzy match score of query vs item label               | Existing matcher                  |
| 2   | **Open Count**       | Normalized launch frequency                            | Existing open count DB            |
| 3   | **Recency**          | Normalized position in MRU list                        | New: track last-opened timestamps |
| 4   | **Is Work Profile**  | Binary — work profile apps                             | `AppDrawerAdapter` flag           |
| 5   | **Is Contact**       | Binary — item is a contact                             | Item type                         |
| 6   | **Is Smart Result**  | Binary — item is a calculator/URL/etc result           | Item type                         |
| 7   | **Transition Score** | How often this item follows the previously opened item | New: transition table in DB       |
| 8   | **Query Length**     | Normalized length of current search string             | Live query                        |

**Total: 8 features.** Small enough to hand-roll without TFLite if preferred.

> Deliberately excluded for now: time-of-day, location, WiFi, Bluetooth. Add in a later phase.

---

## 4. Model

### Architecture

```
Input (8) → Linear(8→16) → BatchNorm → LeakyReLU
          → Dropout(0.1)
          → Linear(16→8) → BatchNorm → LeakyReLU
          → Linear(8→1)  → Score
```

~450 parameters. Trivial to run in Kotlin without any ML library.

At inference time, fuse BatchNorm into the preceding Linear weights so inference is just matrix multiplies.

### Loss

Pairwise hinge loss over each selection event:

```
loss = max(0, margin - score(chosen) + score(unchosen_i))
```

for every other item visible in the list at time of selection.

### Training

- Triggered after every selection, deferred via `lifecycleScope.launch(Dispatchers.IO)`
- 3–5 gradient steps per event (AdamW, lr=1e-3, weight decay=1e-4)
- Warmup: first 20 selections use frecency fallback, model weight linearly increases after
- Weights persisted to a file in internal storage after each training step

---

## 5. Scoring Pipeline

```
keystroke
  → run existing fuzzy filter (unchanged)
  → for each surviving item:
      build feature vector
      model.score(featureVector)
  → sort descending by score
  → render list
```

For **smart results** (calculator, currency, etc.): keep them pinned at the top if they match — don't put them through the ranker. They are deterministic answers, not navigational items. The web search fallback also stays pinned at the bottom.

---

## 6. Data to Collect

### 6.1 Selection Events

On every item tap, record:

```kotlin
data class SelectionEvent(
    val itemId: String,        // packageName, contactId, or smartType string
    val itemType: ItemType,
    val query: String,
    val rankAtSelection: Int,  // position in list when tapped
    val visibleItems: List<String>, // all items visible at time of tap (for pairwise loss)
    val timestamp: Long
)
```

Store in a Room table. Prune events older than 90 days.

### 6.2 Transition Table

A sparse `Map<String, Map<String, Int>>` — `previousItem → nextItem → count`.  
Stored in SQLite. Used to compute feature #7.

### 6.3 MRU List

A simple ordered list of last 100 opened item IDs. Persisted in SharedPreferences or Room.

---

## 7. Cold Start

| Selections so far | Ranking strategy                               |
| ----------------- | ---------------------------------------------- |
| 0–20              | Pure frecency (existing open count sort)       |
| 20–50             | Weighted blend: `0.5 * frecency + 0.5 * model` |
| 50+               | Full model score                               |

Linear blend weight stored as a scalar, incremented per selection event.

No UI needed — the transition is invisible to the user.

---

## 8. Files to Create / Modify

| File                   | Change                                                          |
| ---------------------- | --------------------------------------------------------------- |
| `DrawerItem.kt`        | New — sealed class for unified item model                       |
| `FeatureExtractor.kt`  | New — builds `FloatArray` per item                              |
| `NeuralRanker.kt`      | New — model weights, forward pass, training step                |
| `RankerDatabase.kt`    | New — Room DB for selection events + transition table           |
| `AppDrawerAdapter.kt`  | Modify — wrap items in `DrawerItem`, call ranker before binding |
| `AppDrawerFragment.kt` | Modify — trigger training on item tap, pass query to extractor  |

---

## 9. What to Validate

- [ ] Ranked list order changes after 20+ selections
- [ ] Training step completes < 10ms on main device (log it)
- [ ] Cold start fallback works with zero selection history
- [ ] Work profile apps still show indicator after wrapping in `DrawerItem`
- [ ] Auto-launch (1 match) still fires correctly after rerank
- [ ] Hidden apps don't appear in training data
- [ ] Model weights survive app restart

---

## 10. Out of Scope (This Phase)

- Time, location, WiFi, Bluetooth context signals
- Per-contact action learning (call vs SMS)
- Home screen widget
- Debug/transparency UI
- Export/import model weights
