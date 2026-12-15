/**
 * Advanced Lock Code Manager
 *
 * Adds a lock code when its schedule window opens and deletes it when the window closes.
 * The lock does no scheduling; the hub does. All codes live in this app's state, PINs encrypted.
 *
 * https://github.com/admingfe/hubitat-advanced-lockcodemanager
 * Copyright (c) 2026 Going Fast Enough LLC. MIT licence, see LICENSE.
 *
 * Safety rules (see docs/architecture.md):
 *  - Only slots the app owns are ever changed: its own codes, imported codes, and the check slot.
 *    A slot holding a code the app does not manage is never deleted or overwritten.
 *  - Never log a PIN. Show one only when the owner clicks Show PIN(s); it hides again on leaving the page.
 *  - One command per lock at a time; each is confirmed against the lock's lockCodes before the next.
 */

import groovy.json.JsonSlurper
import groovy.transform.Field
import java.util.concurrent.ConcurrentHashMap
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@Field static final String APP_VERSION = "0.7.7"
@Field static final int MAX_ATTEMPTS = 3
@Field static final int CONFIRM_TIMEOUT_SEC = 45
@Field static final int RETRY_AFTER_FAIL_MIN = 60
@Field static final int USE_NOTIFY_GAP_MIN = 10
@Field static final String CHECK_NAME = "Lock check"
@Field static final int MAX_LOG = 100
@Field static final int MAX_WINDOWS = 4
@Field static final int HORIZON_DAYS = 8
@Field static final Map DAY_NAMES = ["1": "Mon", "2": "Tue", "3": "Wed", "4": "Thu", "5": "Fri", "6": "Sat", "7": "Sun"]
@Field static final Map MODES = ["always": "Always on", "scheduled": "Scheduled", "disabled": "Disabled"]

definition(
    name: "Advanced Lock Code Manager",
    namespace: "gfe",
    author: "GFE",
    description: "Lock codes with per-code day and time schedules",
    category: "Safety & Security",
    singleThreaded: true,
    iconUrl: "",
    iconX2Url: "",
    importUrl: "https://raw.githubusercontent.com/admingfe/hubitat-advanced-lockcodemanager/main/apps/AdvancedLockCodeManager.groovy"
)

preferences {
    page(name: "activePage")
    page(name: "inactivePage")
    page(name: "editPage")
    page(name: "schedulesPage")
    page(name: "scheduleEditPage")
    page(name: "importPage")
    page(name: "logPage")
    page(name: "settingsPage")
}

// =====================================================================================
// Pure schedule logic: no hub calls, covered by tests/run-tests.groovy
// =====================================================================================

int hhmmToMin(String hm) {
    String[] p = hm.split(":")
    return (p[0] as int) * 60 + (p[1] as int)
}

/** A window {days: ["1".."7"], start: "HH:mm", end: "HH:mm"}. end < start runs past midnight; end == start is all day. */
boolean windowOpen(Map w, int dow, int prevDow, int minute) {
    List days = (w?.days ?: []).collect { it as int }
    if (!days || !w.start || !w.end) return false
    int s = hhmmToMin(w.start as String)
    int e = hhmmToMin(w.end as String)
    if (s < e) return days.contains(dow) && minute >= s && minute < e
    if (s == e) return days.contains(dow)
    return (days.contains(dow) && minute >= s) || (days.contains(prevDow) && minute < e)
}

/**
 * Turned off by hand. These codes are on the Inactive page and never on the lock. Codes saved
 * before 0.6.0 used mode "disabled" for this.
 */
boolean isTurnedOff(Map code) {
    return code?.enabled == false || code?.mode == "disabled"
}

/** True when the PIN should work at ms: turned on, within its dates, and inside its hours. */
boolean isCodeActive(Map code, long ms, ZoneId zone) {
    if (!code || isTurnedOff(code)) return false
    ZonedDateTime t = Instant.ofEpochMilli(ms).atZone(zone)
    LocalDate d = t.toLocalDate()
    if (code.startDate && d.isBefore(LocalDate.parse(code.startDate as String))) return false
    if (code.endDate && d.isAfter(LocalDate.parse(code.endDate as String))) return false
    if (code.mode == "always") return true
    int minute = t.getHour() * 60 + t.getMinute()
    int dow = t.getDayOfWeek().getValue()
    int prev = dow == 1 ? 7 : dow - 1
    return codeWindows(code).any { Map w -> windowOpen(w, dow, prev, minute) }
}

/**
 * A scheduled code uses its shared schedule's windows (scheduleId) or its own custom ones.
 * A missing schedule gives no windows, so the code is never active: it fails closed.
 */
List codeWindows(Map code) {
    if (code?.scheduleId) return (((state.schedules ?: [:])[code.scheduleId as String] as Map)?.windows ?: []) as List
    return (code?.windows ?: []) as List
}

/** Every instant after ms at which this code could open or close, within the horizon. */
List boundaries(Map code, long ms, ZoneId zone) {
    if (!code || isTurnedOff(code)) return []
    if (code.mode == "always" && !code.startDate && !code.endDate) return []
    LocalDate today = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    TreeSet out = new TreeSet()
    for (int i = -1; i <= HORIZON_DAYS; i++) {
        LocalDate d = today.plusDays(i)
        out << d.atStartOfDay(zone).toInstant().toEpochMilli()
        if (code.mode == "scheduled") {
            codeWindows(code).each { Map w ->
                [w.start, w.end].each { hm ->
                    if (hm) out << d.atTime(LocalTime.parse(hm as String)).atZone(zone).toInstant().toEpochMilli()
                }
            }
        }
    }
    return out.findAll { it > ms } as List
}

/** When this code next turns on or off, or null if it does not change within the horizon. */
Long nextChange(Map code, long ms, ZoneId zone) {
    boolean cur = isCodeActive(code, ms, zone)
    for (b in boundaries(code, ms, zone)) {
        if (isCodeActive(code, b as long, zone) != cur) return b as Long
    }
    return null
}

/** Earliest boundary across all codes, used to schedule the next sync. */
Long nextTick(Map codes, long ms, ZoneId zone) {
    Long best = null
    (codes ?: [:]).values().each { Map c ->
        List b = boundaries(c, ms, zone)
        if (b && (best == null || (b[0] as long) < best)) best = b[0] as Long
    }
    return best
}

/** slot -> code for every code that should be on this lock right now. */
Map desiredForLock(Map codes, String lockId, long ms, ZoneId zone) {
    Map out = [:]
    (codes ?: [:]).values().each { Map c ->
        if ((c.lockIds ?: []).collect { it as String }.contains(lockId) && isCodeActive(c, ms, zone)) {
            out[c.slot as int] = c
        }
    }
    return out
}

/**
 * Compare what should be on the lock with what is on it, inside the reserved range only.
 * desiredPins: slot -> PIN. current: slot -> [name:, code:]. A code the driver will not reveal
 * (blank or masked) counts as matching, so an unreadable PIN never causes an endless re-set.
 * owned: slots this app put on the lock. A code in the range that the app did not put there is
 * never deleted, so a badly chosen range cannot wipe codes set elsewhere. Owned slots outside
 * the range (codes taken over by Import, in place) are checked too.
 */
List planActions(Map desiredPins, Map current, int first, int last, Set owned) {
    List actions = []
    TreeSet slots = new TreeSet((first..last).toList())
    owned.each { slots << (it as int) }
    for (int slot : slots) {
        String want = desiredPins[slot] as String
        Map have = current[slot] as Map
        if (want != null) {
            String haveCode = have?.code as String
            boolean readable = haveCode && haveCode ==~ /\d+/
            if (have == null || (readable && haveCode != want)) actions << [op: "set", slot: slot]
        } else if (have != null && owned.contains(slot)) {
            actions << [op: "delete", slot: slot]
        }
    }
    return actions
}

/** lockCodes attribute -> slot(int) -> [name:, code:]. Decrypts if the driver encrypts it. */
Map parseLockCodes(String raw) {
    if (!raw) return [:]
    String json = raw.trim().startsWith("{") ? raw : decryptLockCodes(raw)
    if (!json) return [:]
    Map parsed = new JsonSlurper().parseText(json) as Map
    Map out = [:]
    parsed.each { k, v -> if ((k as String).isInteger()) out[(k as String) as int] = v }
    return out
}

/** The last slot of the range is kept for the daily check's throwaway code, so codes never get it. */
Integer firstFreeSlot(Map codes, int first, int last, String exceptId, Set occupied = [] as Set) {
    Set used = (codes ?: [:]).values().findAll { it.id != exceptId }.collect { it.slot as int } as Set
    used.addAll(occupied.collect { it as int })      // slots holding codes this app does not manage
    for (int s = first; s < last; s++) if (!used.contains(s)) return s
    return null
}

/**
 * Returns a list of problems with a code before it is saved. pinPlain is null when unchanged.
 * foreignPins: lockId -> PINs already on that lock outside this app (the lock rejects duplicates).
 */
List validateCode(Map code, String pinPlain, Map codes, Map lockCodeLength, Map foreignPins) {
    List errs = []
    if (!code.name?.trim()) errs << "Name is required."
    else if ((codes ?: [:]).values().any { it.id != code.id && (it.name as String)?.trim()?.equalsIgnoreCase(code.name.trim()) }) {
        errs << "Another code already has this name. Names must differ so use notices name the right person."
    }
    if (!code.lockIds) errs << "Pick at least one lock."
    if (pinPlain == null && !code.pin) errs << "PIN is required."
    if (pinPlain != null) {
        if (!(pinPlain ==~ /\d{4,8}/)) errs << "PIN must be 4 to 8 digits."
        (code.lockIds ?: []).each { lid ->
            Integer len = lockCodeLength[lid as String] as Integer
            if (len && pinPlain.length() != len) errs << "This lock needs ${len}-digit PINs."
        }
    }
    String pin = pinPlain != null ? pinPlain : (code.pin ? pinOf(code.pin as String) : null)
    if (pin) {
        (code.lockIds ?: []).each { lid ->
            if (((foreignPins ?: [:])[lid as String] ?: []).contains(pin)) errs << "That PIN is already on the lock as a code this app does not manage."
        }
        (codes ?: [:]).values().each { Map other ->
            if (other.id == code.id || isTurnedOff(other)) return
            boolean sharesLock = (other.lockIds ?: []).any { (code.lockIds ?: []).contains(it) }
            if (sharesLock && pinOf(other.pin as String) == pin) errs << "Another code (${other.name}) already uses this PIN on the same lock."
        }
    }
    if (code.mode == "scheduled" && code.scheduleId && !(state.schedules ?: [:])[code.scheduleId as String]) {
        errs << "That schedule no longer exists. Pick another."
    } else if (code.mode == "scheduled" && !code.scheduleId && !(code.windows ?: []).any { it.days && it.start && it.end }) {
        errs << "Custom hours need at least one window with days and times."
    }
    if (code.startDate && code.endDate && LocalDate.parse(code.endDate as String).isBefore(LocalDate.parse(code.startDate as String))) {
        errs << "End date is before start date."
    }
    return errs.unique()
}

// =====================================================================================
// Lifecycle
// =====================================================================================

def installed() { initialize() }

def updated() {
    state.failed = [:]   // pressing Done means "try everything again now"
    unsubscribe()
    unschedule()
    initialize()
}

def initialize() {
    state.initVersion = APP_VERSION
    if (state.codes == null) state.codes = [:]
    if (state.queue == null) state.queue = [:]
    if (state.inflight == null) state.inflight = [:]
    if (state.log == null) state.log = []
    if (state.owned == null) state.owned = [:]
    if (state.failed == null) state.failed = [:]
    if (state.schedules == null) {
        // Most codes are Always on or daytime (friends, contractors, cleaners).
        state.schedules = ["s1": [id: "s1", name: "Daytime", windows: [[days: ["1", "2", "3", "4", "5", "6", "7"], start: "08:00", end: "19:00"]]]]
    }
    if (settings.locks) {
        subscribe(settings.locks, "codeChanged", "codeChangedHandler")
        subscribe(settings.locks, "lockCodes", "lockCodesHandler")
        subscribe(settings.locks, "lastCodeName", "codeUsedHandler")
    }
    subscribe(location, "systemStart", "systemStartHandler")
    runEvery15Minutes("reconcile")
    // A full read asks the lock for every slot (250 on this lock): minutes of radio traffic and
    // battery, and an hour if the lock is not answering. Off unless chosen in Settings.
    if (settings.nightlyRead) schedule("0 30 3 ? * *", "refreshLockCodes")
    schedule("0 15 3 ? * *", "dailyHealthCheck")
    sync("initialize")
}

def systemStartHandler(evt) { sync("hub restart") }
def reconcile() { sync("15-minute check") }
def tick() { sync("schedule") }

def refreshLockCodes() {
    (settings.locks ?: []).each { it.getCodes() }
}

ZoneId hubZone() {
    return (location?.timeZone ?: TimeZone.getDefault()).toZoneId()
}

int slotFirst() { (settings.slotFirst ?: 100) as int }
int slotLast() { (settings.slotLast ?: 149) as int }

/** Slots this app has put on a lock, plus every slot assigned to one of its codes on that lock. */
Set ownedSlots(String lockId) {
    Set s = ((state.owned ?: [:])[lockId] ?: []).collect { it as int } as Set
    (state.codes ?: [:]).values().each { c ->
        if ((c.lockIds ?: []).collect { it as String }.contains(lockId)) s << (c.slot as int)
    }
    return s
}

def markOwned(String lockId, int slot, boolean owned) {
    Map all = state.owned ?: [:]
    List l = ((all[lockId] ?: []) as List).collect { it as int }
    l.removeAll { it == slot }
    if (owned) l << slot
    all[lockId] = l
    state.owned = all
}

Map failedEntry(String lockId, int slot) {
    return ((state.failed ?: [:])[lockId] ?: [:])[slot as String] as Map
}

def setFailed(String lockId, int slot, Map entry) {
    Map all = state.failed ?: [:]
    Map m = (all[lockId] ?: [:]) as Map
    if (entry == null) m.remove(slot as String) else m[slot as String] = entry
    all[lockId] = m
    state.failed = all
}

/**
 * Decrypted PINs, keyed by their encrypted form, in hub memory only (never in state or logs).
 * decrypt() takes about 0.5 s per call on a C-7, so decrypting every code on every sync made
 * each button press take over 10 s with 20 codes. Emptied when the app code is re-saved.
 */
@Field static final Map PIN_CACHE = new ConcurrentHashMap()

/** Decrypted lockCodes values by ciphertext, for drivers that encrypt them. A few entries only. */
@Field static final Map LOCKCODES_CACHE = new ConcurrentHashMap()

String decryptLockCodes(String raw) {
    String json = LOCKCODES_CACHE[raw] as String
    if (json == null) {
        json = decrypt(raw)
        if (json != null) {
            if (LOCKCODES_CACHE.size() > 8) LOCKCODES_CACHE.clear()
            LOCKCODES_CACHE[raw] = json
        }
    }
    return json
}

String pinOf(String enc) {
    if (!enc) return null
    String p = PIN_CACHE[enc] as String
    if (p == null) {
        p = decrypt(enc)
        if (p != null) PIN_CACHE[enc] = p
    }
    return p
}

/** Tell the owner once per code that its stored PIN could not be read, so it was left alone. */
def warnUnreadable(Map c) {
    List told = ((state.unreadableTold ?: []) as List)
    if (told.contains(c.id)) return
    state.unreadableTold = told + [c.id]
    addLog("app", "Could not read the stored PIN of ${c.name}; left it as it is on the lock")
    notifyOwner("Lock codes: could not read the stored PIN of ${c.name}. It was left as it is on the lock. Open the code and save its PIN again.")
}

def lockById(String id) { (settings.locks ?: []).find { it.id as String == id } }

/** Bring every lock in line with the schedule, then set the timer for the next change. */
def sync(String reason) {
    // Deploying new code does not re-run initialize(); do it here so new subscriptions and
    // schedules take effect within 15 minutes without anyone pressing Done.
    if (state.initVersion != APP_VERSION) {
        unsubscribe()
        unschedule()
        initialize()
        return
    }
    long t = now()
    ZoneId zone = hubZone()
    Map codes = state.codes ?: [:]
    // A command that was never confirmed or timed out (a lost timer, a hub restart mid-send) must
    // not block the lock forever: treat anything older than two timeouts as unconfirmed.
    (state.inflight ?: [:]).keySet().collect { it as String }.each { String lid ->
        Map op = (state.inflight ?: [:])[lid] as Map
        if (op && !confirm(lid) && t - ((op.sentAt ?: 0) as long) >= 2 * CONFIRM_TIMEOUT_SEC * 1000L) {
            retryOrGiveUp(lid, "no confirmation from the lock")
        }
    }
    (settings.locks ?: []).each { lock ->
        String lid = lock.id as String
        Map desired = desiredForLock(codes, lid, t, zone)
        Map desiredPins = [:]
        Set unreadable = [] as Set
        desired.each { slot, c ->
            String pin = pinOf(c.pin as String)
            if (pin) desiredPins[slot] = pin
            else { unreadable << (slot as int); warnUnreadable(c as Map) }
        }
        Map current = parseLockCodes(lock.currentValue("lockCodes") as String)
        planActions(desiredPins, current, slotFirst(), slotLast(), ownedSlots(lid)).each { Map a ->
            // A PIN that cannot be decrypted is unknown, not unwanted: never delete it from the door.
            if (unreadable.contains(a.slot as int)) return
            // For a delete, name the code that owns the slot so the log reads well.
            Map c = (desired[a.slot as int] ?: codes.values().find { (it.slot as int) == (a.slot as int) }) as Map
            Map f = failedEntry(lid, a.slot as int)
            if (f && t - (f.t as long) < RETRY_AFTER_FAIL_MIN * 60000L) return   // back off after a failure
            enqueue(lid, [op: a.op, slot: a.slot, codeId: c?.id, attempts: 0])
        }
        pump(lid)
    }
    // Keep only PINs that a code still uses (drops deleted codes, old PINs and check codes).
    Set inUse = codes.values().collect { it.pin as String }.findAll { it } as Set
    PIN_CACHE.keySet().retainAll(inUse)
    Long next = nextTick(codes, t, zone)
    if (next != null) runOnce(new Date(next), "tick", [overwrite: true])
    logDebug("sync (${reason}) done; next change ${next ? fmt(next) : 'none'}")
}

// =====================================================================================
// Command queue: one command per lock, confirmed, retried, then notified
// =====================================================================================

def enqueue(String lockId, Map op) {
    Map queues = state.queue ?: [:]
    List q = (queues[lockId] ?: []) as List
    Map inflight = (state.inflight ?: [:])[lockId] as Map
    if (inflight && inflight.slot == op.slot && inflight.op == op.op && inflight.codeId == op.codeId) return
    q.removeAll { it.slot == op.slot }
    q << op
    queues[lockId] = q
    state.queue = queues
}

def pump(String lockId) {
    Map inflightAll = state.inflight ?: [:]
    if (inflightAll[lockId]) return
    Map queues = state.queue ?: [:]
    List q = (queues[lockId] ?: []) as List
    if (!q) return
    Map op = q.remove(0) as Map
    queues[lockId] = q
    state.queue = queues
    def lock = lockById(lockId)
    Map code = codeForOp(op)
    if (!lock || (op.op == "set" && !code)) {
        pump(lockId)
        return
    }
    op.attempts = ((op.attempts ?: 0) as int) + 1
    op.sentAt = now()
    inflightAll[lockId] = op
    state.inflight = inflightAll
    if (op.op == "set") {
        lock.setCode(op.slot as int, pinOf(code.pin as String), code.name as String)
    } else {
        lock.deleteCode(op.slot as int)
    }
    logDebug("${lock.displayName}: sent ${op.op} slot ${op.slot}, attempt ${op.attempts}")
    runIn(CONFIRM_TIMEOUT_SEC, "checkInflight", [overwrite: true])
}

/** The code an op is about: one of ours, or the daily check's throwaway code. */
Map codeForOp(Map op) {
    if (op.check) return [name: CHECK_NAME, pin: op.pin]
    return op.codeId ? (state.codes ?: [:])[op.codeId] as Map : null
}

boolean opSatisfied(Map op, Map current, Map code) {
    Map have = current[op.slot as int] as Map
    if (op.op == "delete") return have == null
    if (have == null) return false
    String haveCode = have.code as String
    if (!(haveCode ==~ /\d+/)) return true
    return code && haveCode == pinOf(code.pin as String)
}

/** Returns true when the in-flight command for this lock is confirmed. */
boolean confirm(String lockId) {
    Map op = (state.inflight ?: [:])[lockId] as Map
    def lock = lockById(lockId)
    if (!op || !lock) return false
    Map code = codeForOp(op)
    Map current = parseLockCodes(lock.currentValue("lockCodes") as String)
    if (!opSatisfied(op, current, code)) return false
    markOwned(lockId, op.slot as int, op.op == "set")
    Map lc = state.lastConfirmed ?: [:]
    lc[lockId] = now()
    state.lastConfirmed = lc
    if (op.check && op.op == "set") {
        // The lock took a change: healthy. Remove the throwaway code right away.
        boolean wasBad = ((state.health ?: [:])[lockId] as Map)?.ok == false
        setHealth(lockId, true)
        addLog(lock.displayName as String, "Daily check passed: the lock accepted a code change")
        if (wasBad) sendNotice("${lock.displayName} is working again: it accepted a code change.")
        clearInflight(lockId)
        enqueue(lockId, [op: "delete", slot: op.slot, check: true, attempts: 0])
        pump(lockId)
        return true
    }
    String what = op.op == "set" ? "Added" : "Deleted"
    boolean recovered = failedEntry(lockId, op.slot as int) != null
    setFailed(lockId, op.slot as int, null)
    addLog(lock.displayName as String, "${what} ${code?.name ?: 'code'} in slot ${op.slot}" + (recovered ? " (after earlier failures)" : ""))
    clearInflight(lockId)
    pump(lockId)
    return true
}

def clearInflight(String lockId) {
    Map inflightAll = state.inflight ?: [:]
    inflightAll.remove(lockId)
    state.inflight = inflightAll
}

def retryOrGiveUp(String lockId, String why) {
    Map op = (state.inflight ?: [:])[lockId] as Map
    if (!op) return
    def lock = lockById(lockId)
    String lockName = lock?.displayName ?: lockId
    Map code = codeForOp(op)
    String codeName = code?.name ?: "code"
    clearInflight(lockId)
    if ((op.attempts as int) < MAX_ATTEMPTS) {
        logDebug("${lockName}: ${op.op} slot ${op.slot} ${why}; retrying")
        Map queues = state.queue ?: [:]
        List q = (queues[lockId] ?: []) as List
        q.removeAll { it.slot == op.slot }
        q.add(0, op)
        queues[lockId] = q
        state.queue = queues
    } else if (op.check && op.op == "set") {
        boolean first = ((state.health ?: [:])[lockId] as Map)?.ok != false
        setHealth(lockId, false)
        String msg = "${lockName} is not accepting code changes (daily check). Codes already on it still work, but new or changed codes will not reach it. Pull its batteries for 30 seconds, then press Retry now in the app."
        addLog(lockName, "FAILED: " + msg)
        if (first) notifyOwner(msg)
    } else {
        String msg = "${lockName}: could not ${op.op} ${codeName} in slot ${op.slot} after ${MAX_ATTEMPTS} tries (${why}). Retrying every ${RETRY_AFTER_FAIL_MIN} minutes."
        boolean first = failedEntry(lockId, op.slot as int) == null
        setFailed(lockId, op.slot as int, [t: now(), op: op.op, codeId: op.codeId, why: why])
        addLog(lockName, "FAILED: " + msg)
        if (first) notifyOwner("Lock code problem - " + msg)
    }
    pump(lockId)
}

def codeChangedHandler(evt) {
    String lockId = evt.device.id as String
    if (!(state.inflight ?: [:])[lockId]) return
    if (evt.value == "failed") {
        retryOrGiveUp(lockId, "lock reported failure")
    } else {
        confirm(lockId)
    }
}

def lockCodesHandler(evt) {
    confirm(evt.device.id as String)
}

/** The lock reports the name of the code that opened it (lastCodeName). */
def codeUsedHandler(evt) {
    String lockId = evt.device.id as String
    String name = evt.value as String
    def lock = lockById(lockId)
    String lockName = lock?.displayName ?: lockId
    long t = now()
    // The lock reports the name stored in the slot, which is the code's name when it was last
    // sent. A renamed or imported code keeps its old name on the lock, so match by slot first.
    Set slots = lock ? parseLockCodes(lock.currentValue("lockCodes") as String).findAll { k, v -> (v?.name as String) == name }.keySet().collect { it as int } as Set : [] as Set
    (state.codes ?: [:]).values().findAll { c ->
        (c.lockIds ?: []).collect { it as String }.contains(lockId) && (slots.contains(c.slot as int) || (c.name as String) == name)
    }.each { Map c ->
        addLog(lockName, "Unlocked by ${c.name}")
        if (c.notifyOnUse != true) return
        Map last = state.useNotified ?: [:]
        Long prev = last[c.id as String] as Long
        if (prev != null && t - prev < USE_NOTIFY_GAP_MIN * 60000L) return
        last[c.id as String] = t
        state.useNotified = last
        sendNotice("${c.name} unlocked ${lockName} at ${fmtTime(t)}")
    }
}

def setHealth(String lockId, boolean ok) {
    Map h = state.health ?: [:]
    h[lockId] = [ok: ok, t: now()]
    state.health = h
}

/**
 * Once a day, prove each lock still accepts code changes (on 2026-12-11 the lock silently stopped
 * until its batteries were pulled). Skipped for a lock that confirmed a real change in the last day.
 * Otherwise a random throwaway code goes into the range's last slot and is deleted once confirmed.
 */
def dailyHealthCheck() { runHealthCheck(false) }

def runHealthCheck(boolean onlyUnhealthy) {
    long t = now()
    (settings.locks ?: []).each { lock ->
        String lid = lock.id as String
        boolean unhealthy = ((state.health ?: [:])[lid] as Map)?.ok == false
        if (onlyUnhealthy && !unhealthy) return
        Long lastOk = (state.lastConfirmed ?: [:])[lid] as Long
        if (!unhealthy && lastOk != null && t - lastOk < 24L * 3600000L) return
        Map current = parseLockCodes(lock.currentValue("lockCodes") as String)
        Set taken = current.values().collect { it?.code as String } as Set
        List lengths = current.values().collect { (it?.code as String)?.length() }.findAll { it }
        int len = lengths ? (lengths.countBy { it }.max { it.value }.key as int) : 4
        String pin = null
        Random rnd = new Random()
        while (pin == null || taken.contains(pin)) {
            pin = (1..len).collect { rnd.nextInt(10) }.join("")
        }
        markOwned(lid, slotLast(), true)   // so a leftover check code is always cleaned up
        enqueue(lid, [op: "set", slot: slotLast(), check: true, pin: encrypt(pin), attempts: 0])
        pump(lid)
    }
}

def checkInflight() {
    long t = now()
    boolean waiting = false
    (state.inflight ?: [:]).keySet().collect { it as String }.each { String lid ->
        if (confirm(lid)) return
        Map op = (state.inflight ?: [:])[lid] as Map
        if (!op) return
        if (t - (op.sentAt as long) >= (CONFIRM_TIMEOUT_SEC - 5) * 1000L) {
            retryOrGiveUp(lid, "no confirmation from the lock")
        } else {
            waiting = true
        }
    }
    if (waiting || (state.inflight ?: [:])) runIn(CONFIRM_TIMEOUT_SEC, "checkInflight", [overwrite: true])
}

// =====================================================================================
// Logging and notifications (never include a PIN)
// =====================================================================================

def addLog(String lockName, String msg) {
    List l = (state.log ?: []) as List
    l.add(0, [t: now(), lock: lockName, msg: msg])
    while (l.size() > MAX_LOG) l.remove(l.size() - 1)
    state.log = l
    log.info "${lockName}: ${msg}"
}

def notifyOwner(String msg) {
    log.warn msg
    (settings.notifyDevices ?: []).each { it.deviceNotification(msg) }
}

/** An everyday notice (a code was used, a lock recovered): not a warning. */
def sendNotice(String msg) {
    log.info msg
    (settings.notifyDevices ?: []).each { it.deviceNotification(msg) }
}

def logDebug(String msg) { if (settings.logEnable) log.debug msg }

String fmtTime(Long ms) {
    return Instant.ofEpochMilli(ms).atZone(hubZone()).format(DateTimeFormatter.ofPattern("h:mm a"))
}

/**
 * Colours each Active row: green when its PIN works now, darker grey when not. The hub draws an
 * href as <button name="_action_href_<name>|<page>|<n>">, so a style rule can match it by name.
 */
String rowColorStyle(Map worksById) {
    String css = worksById.collect { id, works ->
        "button[name^='_action_href_edit_${id}|']{background-color:${works ? 'rgba(46,125,50,0.35)' : 'rgba(128,128,128,0.3)'} !important}"
    }.join("")
    return "<style>${css}</style>"
}

/** For a turned-on code: "works now", "works until 7:00 PM today", "works from 8:00 AM tomorrow". */
String worksText(Map c, long t, ZoneId zone) {
    boolean now = isCodeActive(c, t, zone)
    Long nc = nextChange(c, t, zone)
    if (now) return nc ? "works until ${whenText(nc, t)}" : "works now"
    if (c.endDate && Instant.ofEpochMilli(t).atZone(zone).toLocalDate().isAfter(LocalDate.parse(c.endDate as String))) return "ended ${c.endDate}"
    return nc ? "works from ${whenText(nc, t)}" : "does not work in the next week"
}

/** "7:00 PM today", "8:00 AM tomorrow", or "Thu Jan 7, 9:00 AM". */
String whenText(Long ms, Long nowMs) {
    ZoneId z = hubZone()
    LocalDate d = Instant.ofEpochMilli(ms).atZone(z).toLocalDate()
    LocalDate today = Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate()
    if (d == today) return "${fmtTime(ms)} today"
    if (d == today.plusDays(1)) return "${fmtTime(ms)} tomorrow"
    return fmt(ms)
}

String fmt(Long ms) {
    if (ms == null) return ""
    return Instant.ofEpochMilli(ms).atZone(hubZone()).format(DateTimeFormatter.ofPattern("EEE MMM d, h:mm a"))
}

// =====================================================================================
// Pages
// =====================================================================================

def navRow(String current) {
    section {
        [["activePage", "Active"], ["inactivePage", "Inactive"], ["schedulesPage", "Schedules"], ["logPage", "Log"], ["settingsPage", "Settings"]].each { p ->
            href(name: "nav_${p[0]}", page: p[0], title: (p[0] == current ? "<b>${p[1]}</b>" : p[1]), width: 2, params: [:])
        }
    }
}

/** Per lock: is this code really on it, being sent, or failing? */
String codeLockStatus(Map c, def lock) {
    String lid = lock.id as String
    int slot = c.slot as int
    Map op = (state.inflight ?: [:])[lid] as Map
    if (op && (op.slot as int) == slot) return "sending (try ${op.attempts} of ${MAX_ATTEMPTS})"
    if (((state.queue ?: [:])[lid] ?: []).any { (it.slot as int) == slot }) return "waiting to send"
    if (failedEntry(lid, slot)) return "<span style='color:#e53935'>FAILED: the lock did not accept it, retrying hourly</span>"
    Map have = parseLockCodes(lock.currentValue("lockCodes") as String)[slot] as Map
    return have ? "on the lock" : "not on the lock yet"
}

/**
 * Lock status only when it is not what the schedule wants: sending, waiting, failed, or the
 * code missing (or still present) on a lock. Empty when all is as expected, to keep rows short.
 */
String lockIssueText(Map c, boolean shouldBeOn) {
    List out = []
    (c.lockIds ?: []).each { lid ->
        def lock = lockById(lid as String)
        if (!lock) { out << "lock ${lid} not found"; return }
        String st = codeLockStatus(c, lock)
        boolean normal = shouldBeOn ? st == "on the lock" : st == "not on the lock yet"
        if (!normal) out << "${lock.displayName}: ${st == 'not on the lock yet' ? 'not on the lock' : (!shouldBeOn && st == 'on the lock' ? 'still on the lock' : st)}"
    }
    return out.join("; ")
}

String lockStatusText(Map c) {
    (c.lockIds ?: []).collect { lid ->
        def lock = lockById(lid as String)
        lock ? "${lock.displayName}: ${codeLockStatus(c, lock)}" : "?"
    }.join("; ")
}

String lockNames(Map c) {
    (c.lockIds ?: []).collect { lockById(it as String)?.displayName ?: "?" }.join(", ")
}

String scheduleText(Map c) {
    if (c.mode != "scheduled") return MODES[c.mode] ?: c.mode
    if (c.scheduleId) {
        Map sch = (state.schedules ?: [:])[c.scheduleId as String] as Map
        return sch ? sch.name as String : "missing schedule"
    }
    return windowsText(c.windows as List)
}

String windowsText(List ws) {
    (ws ?: []).collect { w -> "${daysText(w.days as List)} ${hm12(w.start as String)}-${hm12(w.end as String)}" }.join("; ")
}

/** ["1".."7"] -> "Mon-Sun", "Mon-Fri", or "Mon Wed Fri". */
String daysText(List days) {
    List d = (days ?: []).collect { it as int }.sort()
    if (d.size() > 2 && d == ((d[0] as int)..(d[-1] as int)).toList()) return "${DAY_NAMES[d[0] as String]}-${DAY_NAMES[d[-1] as String]}"
    return d.collect { DAY_NAMES[it as String] }.join(" ")
}

String hm12(String hm) {
    if (!hm) return "?"
    return LocalTime.parse(hm).format(DateTimeFormatter.ofPattern("h:mm a"))
}

List byName(Collection codes) {
    return (codes as List).sort { x, y -> (x.name as String ?: "").toLowerCase() <=> (y.name as String ?: "").toLowerCase() }
}

def activePage(params = null) {
    if (!settings.locks) return settingsPage()
    boolean reveal = pinsShownOn("activePage")
    dynamicPage(name: "activePage", title: "Active codes", install: true, uninstall: true) {
        navRow("activePage")
        noticeSection()
        showPinsButton("activePage", reveal)
        long t = now()
        ZoneId zone = hubZone()
        List active = byName((state.codes ?: [:]).values().findAll { !isTurnedOff(it) })
        section {
            if (!active) paragraph "No active codes. Add one, or turn one on from Inactive."
            if (active) paragraph rowColorStyle(active.collectEntries { [(it.id as String): isCodeActive(it, t, zone)] })
            active.each { Map c ->
                String issue = lockIssueText(c, isCodeActive(c, t, zone))
                href(name: "edit_${c.id}", page: "editPage", params: editLink(c.id as String), title: "<b>${htmlEscape(c.name as String)}</b>${c.notifyOnUse ? ' <span title=\'Notifies you when used\'>&#128276;</span>' : ''}", width: 10,
                     description: "${scheduleText(c)} - ${worksText(c, t, zone)} - PIN ${pinText(c, reveal)} - slot ${c.slot}${issue ? '<br>' + issue : ''}")
                input "btnOff_${c.id}", "button", title: "Turn off", width: 2
            }
        }
        List pending = (state.queue ?: [:]).values().flatten() + (state.inflight ?: [:]).values()
        if (pending) section { paragraph "${pending.size()} lock command(s) waiting to be confirmed." }
        (settings.locks ?: []).each { l ->
            Map h = (state.health ?: [:])[l.id as String] as Map
            if (h?.ok == false) section {
                paragraph "<span style='color:#e53935'><b>${l.displayName} is not accepting code changes</b> (daily check ${fmt(h.t as Long)}). Codes already on it still work. Pull its batteries for 30 seconds, then press Retry now.</span>"
                input "btnRetry", "button", title: "Retry now"
            }
        }
        boolean unhealthy = (state.health ?: [:]).values().any { it?.ok == false }
        if (!unhealthy && (state.failed ?: [:]).values().any { it }) section {
            paragraph "<span style='color:#e53935'>The lock did not accept some changes. The app retries every ${RETRY_AFTER_FAIL_MIN} minutes.</span>"
            input "btnRetry", "button", title: "Retry now"
        }
        otherCodesSection(reveal)
    }
}

/**
 * PINs on a list page show only after its Show PINs button, and hide again once you go to any
 * other page. The edit page's own Show PIN is cleared when the editor loads a code.
 */
boolean pinsShownOn(String page) {
    if (state.revealPage != page) state.revealPage = null
    return state.revealPage == page
}

def showPinsButton(String page, boolean reveal) {
    section {
        // Adding a code is an action on the Active list, so it sits here rather than in the tabs.
        if (page == "activePage") href(name: "addCode", page: "editPage", params: editLink("new"), title: "+ Add code", description: "", width: 3)
        input "btnShowPins_${page}", "button", title: reveal ? "Hide PINs" : "Show PINs", width: 2
    }
}

String htmlEscape(String v) {
    return (v ?: "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

String pinText(Map c, boolean reveal) {
    return reveal ? (pinOf(c.pin as String) ?: "?") : "****"
}

/** Codes on each lock that this app does not manage (e.g. set by the built-in Lock Code Manager). */
def otherCodesSection(boolean reveal) {
    section("Other codes on the lock: all active now (not managed by this app)") {
        boolean any = false
        (settings.locks ?: []).each { lock ->
            Set mine = ownedSlots(lock.id as String)
            Map current = parseLockCodes(lock.currentValue("lockCodes") as String)
            List rows = current.findAll { k, v -> !mine.contains(k as int) }
                .collect { k, v -> [name: (v?.name ?: "(no name)") as String, pin: (v?.code ?: "?") as String, slot: k as int] }
                .sort { x, y -> x.name.toLowerCase() <=> y.name.toLowerCase() ?: x.slot <=> y.slot }
            if (rows) {
                any = true
                paragraph "<style>.alcm{border-collapse:collapse}.alcm th,.alcm td{padding:2px 24px 2px 0;text-align:left}</style>" +
                    "<b>${htmlEscape(lock.displayName as String)}</b>" +
                    "<table class='alcm'><tr><th>Name</th><th>PIN</th><th>Slot</th></tr>" +
                    rows.collect { r -> "<tr><td>${htmlEscape(r.name)}</td><td>${reveal ? htmlEscape(r.pin) : '****'}</td><td>${r.slot}</td></tr>" }.join("") +
                    "</table>"
            }
        }
        if (!any) paragraph "None."
    }
}

def inactivePage(params = null) {
    boolean reveal = pinsShownOn("inactivePage")
    dynamicPage(name: "inactivePage", title: "Inactive codes (turned off)") {
        navRow("inactivePage")
        noticeSection()
        showPinsButton("inactivePage", reveal)
        long t = now()
        ZoneId zone = hubZone()
        List inactive = byName((state.codes ?: [:]).values().findAll { isTurnedOff(it) })
        section {
            if (!inactive) paragraph "No codes are turned off."
            inactive.each { Map c ->
                href(name: "edit_${c.id}", page: "editPage", params: editLink(c.id as String), title: "<b>${htmlEscape(c.name as String)}</b>", width: 10,
                     description: "turned off - ${scheduleText(c)} when on - PIN ${pinText(c, reveal)} - slot ${c.slot}")
                input "btnOn_${c.id}", "button", title: "Turn on", width: 2
            }
        }
    }
}

def schedulesPage(params = null) {
    pinsShownOn("")
    dynamicPage(name: "schedulesPage", title: "Schedules") {
        navRow("schedulesPage")
        section {
            paragraph "Codes on a schedule follow it: change its hours here and every code on it moves."
            List all = (state.schedules ?: [:]).values().sort { (it.name as String).toLowerCase() }
            if (!all) paragraph "No schedules yet."
            all.each { Map sch ->
                int n = (state.codes ?: [:]).values().count { it.scheduleId == sch.id } as int
                href(name: "sched_${sch.id}", page: "scheduleEditPage", params: editLink(sch.id as String),
                     title: sch.name as String, description: "${windowsText(sch.windows as List)} - ${n} code${n == 1 ? '' : 's'}")
            }
            href(name: "nav_newSchedule", page: "scheduleEditPage", params: editLink("new"), title: "Add a schedule")
        }
    }
}

List schedKeys() {
    List k = ["s_name", "s_winCount"]
    (0..<MAX_WINDOWS).each { i -> k += ["s_w${i}_days", "s_w${i}_start", "s_w${i}_end"] }
    return k
}

def loadIntoSchedEditor(String id) {
    if (state.pendingSave == "schedule") state.pendingSave = null
    schedKeys().each { app.removeSetting(it) }
    state.schedEditingId = id
    state.schedEditErrors = []
    state.schedEditSaved = false
    Map sch = id == "new" ? null : (state.schedules ?: [:])[id] as Map
    if (!sch) {
        state.schedEditingId = "new"
        app.updateSetting("s_winCount", [type: "number", value: 1])
        return
    }
    app.updateSetting("s_name", [type: "text", value: sch.name])
    List ws = (sch.windows ?: []) as List
    app.updateSetting("s_winCount", [type: "number", value: Math.max(1, ws.size())])
    ws.eachWithIndex { Map w, int i ->
        app.updateSetting("s_w${i}_days", [type: "enum", value: w.days])
        app.updateSetting("s_w${i}_start", [type: "time", value: timeSetting(w.start as String)])
        app.updateSetting("s_w${i}_end", [type: "time", value: timeSetting(w.end as String)])
    }
}

def scheduleEditPage(params = null) {
    String key = params?.id ? "${params.id}|${params.n}" : null
    if (key && key != state.schedEditorKey) {
        loadIntoSchedEditor(params.id as String)
        state.schedEditorKey = key
    }
    if (state.pendingSave == "schedule") flushPendingSave()
    String id = state.schedEditingId ?: "new"
    Map existing = id == "new" ? null : (state.schedules ?: [:])[id] as Map
    dynamicPage(name: "scheduleEditPage", title: existing ? "Edit schedule ${existing.name}" : "Add a schedule") {
        navRow("schedulesPage")
        String result = saveResultText(state.schedEditErrors as List, state.schedEditSaved == true, "Codes on this schedule update within a minute.")
        if (result) section { paragraph result }
        section { input "s_name", "text", title: "Name", required: false }
        int n = Math.min(MAX_WINDOWS, Math.max(1, (settings.s_winCount ?: 1) as int))
        (0..<n).each { i ->
            section("Window ${i + 1}") {
                input "s_w${i}_days", "enum", title: "Days", options: DAY_NAMES, multiple: true, required: false
                input "s_w${i}_start", "time", title: "From", required: false, width: 6
                input "s_w${i}_end", "time", title: "To (earlier than From means it ends the next day)", required: false, width: 6
            }
        }
        section {
            input "s_winCount", "number", title: "Number of windows", range: "1..${MAX_WINDOWS}", submitOnChange: true, required: false
            if (result) paragraph result
            input "btnSchedSave", "button", title: "Save schedule"
            if (existing) input "btnSchedDelete", "button", title: "Delete this schedule"
        }
    }
}

def saveSchedule() {
    String id = state.schedEditingId ?: "new"
    Map all = state.schedules ?: [:]
    String name = (settings.s_name ?: "").trim()
    List ws = windowsFromInputs("s_", (settings.s_winCount ?: 1) as int)
    List errs = []
    if (!name) errs << "Name is required."
    else if (all.values().any { it.id != id && (it.name as String).equalsIgnoreCase(name) }) errs << "Another schedule already has this name."
    if (!ws.any { it.days && it.start && it.end }) errs << "Add at least one window with days and times."
    if (errs) {
        state.schedEditErrors = errs
        state.schedEditSaved = false
        return
    }
    if (id == "new") {
        state.schedSeq = ((state.schedSeq ?: 1) as long) + 1
        id = "s" + state.schedSeq
        while (all[id]) { state.schedSeq = (state.schedSeq as long) + 1; id = "s" + state.schedSeq }
    }
    all[id] = [id: id, name: name, windows: ws]
    state.schedules = all
    state.schedEditingId = id
    state.schedEditErrors = []
    state.schedEditSaved = true
    addLog("app", "Saved schedule ${name} (${windowsText(ws)})")
    sync("schedule saved")
}

def deleteSchedule() {
    String id = state.schedEditingId
    Map all = state.schedules ?: [:]
    Map sch = all[id] as Map
    if (!sch) return
    List users = (state.codes ?: [:]).values().findAll { it.scheduleId == id }.collect { it.name }
    if (users) {
        state.schedEditErrors = ["Still used by ${users.sort().join(', ')}. Move those codes to another schedule first."]
        return
    }
    all.remove(id)
    state.schedules = all
    addLog("app", "Deleted schedule ${sch.name}")
    loadIntoSchedEditor("new")
}

def logPage(params = null) {
    pinsShownOn("")
    dynamicPage(name: "logPage", title: "Recent lock code events") {
        navRow("logPage")
        section {
            List l = (state.log ?: []) as List
            if (!l) paragraph "Nothing yet."
            paragraph l.collect { "${fmt(it.t as Long)} - ${it.lock} - ${it.msg}" }.join("<br>")
        }
    }
}

// ----- Import -----

/** "lockId:slot" -> "Name (slot N)" for codes on the lock below the reserved range, not ours. */
Map importOptions() {
    Map out = [:]
    (settings.locks ?: []).each { l ->
        String lid = l.id as String
        Set mine = ownedSlots(lid)
        parseLockCodes(l.currentValue("lockCodes") as String).sort { it.key }.each { k, v ->
            int slot = k as int
            if (slot >= slotFirst() || mine.contains(slot)) return
            if (!((v?.code as String) ==~ /\d{4,8}/)) return          // masked or unreadable: cannot take over
            out["${lid}:${slot}"] = "${v?.name ?: 'no name'} (slot ${slot})${(settings.locks as List).size() > 1 ? ' on ' + l.displayName : ''}"
        }
    }
    return out
}

def importPage(params = null) {
    pinsShownOn("")
    if (state.pendingSave == "import") flushPendingSave()
    Map opts = importOptions()
    if (settings.i_slots == null && !state.importDone) app.updateSetting("i_slots", [type: "enum", value: opts.keySet() as List])
    dynamicPage(name: "importPage", title: "Import codes already on the lock") {
        navRow("settingsPage")
        if (state.importMsg) section { paragraph "<b>${state.importMsg}</b>" }
        section {
            paragraph "Before you import: remove this lock from the built-in Lock Code Manager, or both apps will change these slots."
            paragraph "Each code you tick is taken over where it is: same slot, same PIN, Always on. Nothing is sent to the lock. Afterwards it shows on Active and you can edit it, give it a schedule, or turn it off. Codes in slot ${slotFirst()} and above are never offered. Untick any code you want to keep outside this app, such as your own."
            if (!opts) paragraph "No codes left to import."
            else {
                input "i_slots", "enum", title: "Codes to take over", options: opts, multiple: true, required: false
                input "btnImport", "button", title: "Take over the ticked codes"
            }
        }
    }
}

def importCodes() {
    List picked = ((settings.i_slots ?: []) as List).collect { it as String }
    Map codes = state.codes ?: [:]
    int n = 0
    picked.each { String key ->
        String lid = key.tokenize(":")[0]
        int slot = key.tokenize(":")[1] as int
        def lock = lockById(lid)
        if (!lock || slot >= slotFirst() || ownedSlots(lid).contains(slot)) return
        Map have = parseLockCodes(lock.currentValue("lockCodes") as String)[slot] as Map
        String pin = have?.code as String
        if (!(pin ==~ /\d{4,8}/)) return
        String name = ((have.name ?: "Slot ${slot}") as String).trim()
        if (codes.values().any { (it.name as String).equalsIgnoreCase(name) }) name = "${name} (slot ${slot})"
        String id = "c${now()}${slot}"
        codes[id] = [id: id, name: name, pin: encrypt(pin), slot: slot, lockIds: [lid], mode: "always", scheduleId: null,
                     enabled: true, notifyOnUse: false, startDate: null, endDate: null, windows: [], imported: true]
        state.codes = codes
        markOwned(lid, slot, true)
        addLog(lock.displayName as String, "Took over ${name} in slot ${slot}")
        n++
    }
    state.codes = codes
    state.importDone = true
    app.updateSetting("i_slots", [type: "enum", value: []])
    state.importMsg = "Took over ${n} code${n == 1 ? '' : 's'}. They are on the Active page."
    sync("import")
}

def settingsPage(params = null) {
    pinsShownOn("")
    dynamicPage(name: "settingsPage", title: "Settings", install: true, uninstall: true) {
        navRow("settingsPage")
        noticeSection()
        section("Locks") {
            input "locks", "capability.lockCodes", title: "Locks this app manages", multiple: true, required: true, submitOnChange: true
        }
        section("Reserved slots") {
            paragraph "New codes go in the first free slot of this range. A slot holding a code this app does not manage is skipped and never changed. Imported codes keep their own slots. Keep your own code above the last slot. The last slot is kept for the daily check's throwaway code."
            input "slotFirst", "number", title: "First slot", defaultValue: 100, range: "1..250", required: true
            input "slotLast", "number", title: "Last slot", defaultValue: 149, range: "1..250", required: true
        }
        section("Notifications") {
            input "notifyDevices", "capability.notification", title: "Send notices to (lock problems, and uses of codes set to Notify on use)", multiple: true, required: false
            input "btnNotifyAll", "button", title: "Turn on Notify on use for every code"
        }
        section("Move codes from Lock Code Manager") {
            href(name: "nav_import", page: "importPage", title: "Import codes already on the lock", description: "Takes them over in their current slots. Nothing is sent to the lock.")
        }
        section("Advanced") {
            input "nightlyRead", "bool", title: "Read every slot from the lock nightly at 03:30 (uses lock battery)", defaultValue: false
            input "logEnable", "bool", title: "Debug logging (never includes PINs)", defaultValue: false
            paragraph "Version ${APP_VERSION}"
        }
    }
}

// ----- Add / Edit -----

List editKeys() {
    List k = ["e_name", "e_pin", "e_locks", "e_mode", "e_startDate", "e_endDate", "e_winCount", "e_notifyOnUse", "e_enabled"]
    (0..<MAX_WINDOWS).each { i -> k += ["e_w${i}_days", "e_w${i}_start", "e_w${i}_end"] }
    return k
}

def clearEditSettings() { editKeys().each { app.removeSetting(it) } }

/** Hubitat time inputs return an ISO date-time; keep HH:mm. */
String toHHmm(def v) {
    if (!v) return null
    String s = v as String
    if (s ==~ /\d{2}:\d{2}/) return s
    return s.length() >= 16 ? s.substring(11, 16) : null
}

String timeSetting(String hm) {
    // A full date-time string so the time picker shows the stored value.
    return hm ? "${LocalDate.now(hubZone())}T${hm}:00.000" : null
}

def loadIntoEditor(String id) {
    state.showListInEditor = false
    if (state.pendingSave == "code") state.pendingSave = null
    clearEditSettings()
    state.editingId = id
    pinsShownOn("")
    state.revealPinId = null
    state.editErrors = []
    state.editSaved = false
    Map c = id == "new" ? null : (state.codes ?: [:])[id] as Map
    if (!c) {
        state.editingId = "new"
        app.updateSetting("e_mode", [type: "enum", value: "always"])
        app.updateSetting("e_notifyOnUse", [type: "bool", value: false])
        app.updateSetting("e_enabled", [type: "bool", value: true])
        app.updateSetting("e_winCount", [type: "number", value: 1])
        List locks = (settings.locks ?: []) as List
        if (locks.size() == 1) app.updateSetting("e_locks", [type: "enum", value: [locks[0].id as String]])
        return
    }
    app.updateSetting("e_name", [type: "text", value: c.name])
    app.updateSetting("e_locks", [type: "enum", value: c.lockIds])
    app.updateSetting("e_mode", [type: "enum", value: whenValue(c)])
    app.updateSetting("e_notifyOnUse", [type: "bool", value: c.notifyOnUse == true])
    app.updateSetting("e_enabled", [type: "bool", value: !isTurnedOff(c)])
    if (c.startDate) app.updateSetting("e_startDate", [type: "date", value: c.startDate])
    if (c.endDate) app.updateSetting("e_endDate", [type: "date", value: c.endDate])
    List ws = (c.windows ?: []) as List
    app.updateSetting("e_winCount", [type: "number", value: Math.max(1, ws.size())])
    ws.eachWithIndex { Map w, int i ->
        app.updateSetting("e_w${i}_days", [type: "enum", value: w.days])
        app.updateSetting("e_w${i}_start", [type: "time", value: timeSetting(w.start as String)])
        app.updateSetting("e_w${i}_end", [type: "time", value: timeSetting(w.end as String)])
    }
}

/**
 * Params for an Add/Edit link. Each drawing of a link gets a new marker `n`. Hubitat re-sends a
 * page's params on every redraw (button press, submitOnChange), and may draw the parent page in
 * between, so the editor reloads only when the marker changes: a real new click.
 */
Map editLink(String id) {
    state.linkSeq = ((state.linkSeq ?: 0) as long) + 1
    return [id: id, n: "${now()}-${state.linkSeq}"]
}

/**
 * The outcome of the last Save, drawn at the top and again just above the Save button, because
 * the hub keeps the scroll position and a message only at the top goes unseen.
 */
String saveResultText(List errs, boolean saved, String savedNote) {
    if (errs) return "<div style='background:rgba(229,57,53,0.18);border-left:4px solid #e53935;color:#e53935;padding:6px 10px'><b>Not saved.</b><br>${errs.join('<br>')}</div>"
    if (saved) return "<div style='background:rgba(46,125,50,0.2);border-left:4px solid #2e7d32;padding:6px 10px'><b>Saved.</b> ${savedNote}</div>"
    return ""
}

def editPage(params = null) {
    String key = params?.id ? "${params.id}|${params.n}" : null
    if (key && key != state.editorKey) {
        loadIntoEditor(params.id as String)
        state.editorKey = key
    }
    if (state.pendingSave == "code") flushPendingSave()
    if (state.showListInEditor) return activePage()
    String id = state.editingId ?: "new"
    Map existing = id == "new" ? null : (state.codes ?: [:])[id] as Map
    dynamicPage(name: "editPage", title: existing ? "Edit ${htmlEscape(existing.name as String)}" : "Add a code") {
        navRow("activePage")
        String result = saveResultText(state.editErrors as List, state.editSaved == true, "The locks update within a minute.")
        if (result) section { paragraph result }
        section("Code") {
            input "e_name", "text", title: "Name", required: false
            input "e_pin", "password", title: existing ? "PIN (leave blank to keep the current one)" : "PIN (4 to 8 digits)", required: false
            Map lockOpts = [:]
            (settings.locks ?: []).each { lockOpts[it.id as String] = it.displayName }
            input "e_locks", "enum", title: "Locks", options: lockOpts, multiple: true, required: false
            if (existing) {
                boolean reveal = state.revealPinId == existing.id
                paragraph "Slot ${existing.slot} - PIN ${reveal ? pinOf(existing.pin as String) : '****'}"
                input "btnShowPin", "button", title: reveal ? "Hide PIN" : "Show PIN"
            }
        }
        section("When") {
            input "e_mode", "enum", title: "When", options: whenOptions(), required: false, submitOnChange: true
            input "e_enabled", "bool", title: "Turned on (off moves it to Inactive and takes it off the lock)", defaultValue: true
            input "e_notifyOnUse", "bool", title: "Notify me when this code is used (at most once every ${USE_NOTIFY_GAP_MIN} minutes)", defaultValue: false
            input "e_startDate", "date", title: "Start date (optional)", required: false
            input "e_endDate", "date", title: "End date (optional)", required: false
        }
        if (settings.e_mode == "custom" || settings.e_mode == "scheduled") {
            int n = Math.min(MAX_WINDOWS, Math.max(1, (settings.e_winCount ?: 1) as int))
            (0..<n).each { i ->
                section("Window ${i + 1}") {
                    input "e_w${i}_days", "enum", title: "Days", options: DAY_NAMES, multiple: true, required: false
                    input "e_w${i}_start", "time", title: "From", required: false, width: 6
                    input "e_w${i}_end", "time", title: "To (earlier than From means it ends the next day)", required: false, width: 6
                }
            }
            section {
                input "e_winCount", "number", title: "Number of windows", range: "1..${MAX_WINDOWS}", submitOnChange: true, required: false
            }
        }
        section {
            if (result) paragraph result
            input "btnSave", "button", title: "Save"
            if (existing) input "btnDelete", "button", title: "Delete this code"
        }
    }
}

/** The When dropdown: Always on, each shared schedule, Custom hours, Disabled. */
Map whenOptions() {
    Map o = ["always": "Always on"]
    (state.schedules ?: [:]).values().sort { (it.name as String).toLowerCase() }.each { sch ->
        o["s:" + sch.id] = "${sch.name} (${windowsText(sch.windows as List)})"
    }
    o["custom"] = "Custom hours for this code"
    return o
}

String whenValue(Map c) {
    if (c.mode == "disabled") return "always"
    if (c.mode == "scheduled") return c.scheduleId ? "s:" + c.scheduleId : "custom"
    return c.mode as String
}

String modeFromWhen(String w) {
    if (!w) return "always"
    if (w == "custom" || w == "scheduled" || w.startsWith("s:")) return "scheduled"
    return w
}

/** Reads up to n windows from inputs named <prefix>w<i>_days / _start / _end. */
List windowsFromInputs(String prefix, int count) {
    List out = []
    int n = Math.min(MAX_WINDOWS, Math.max(1, count))
    (0..<n).each { i ->
        List days = ((settings["${prefix}w${i}_days"] ?: []) as List).collect { it as String }
        String s = toHHmm(settings["${prefix}w${i}_start"])
        String e = toHHmm(settings["${prefix}w${i}_end"])
        if (days || s || e) out << [days: days, start: s, end: e]
    }
    return out
}

/** Builds a code map from the editor inputs. Returns [code, pinPlain]. */
List codeFromEditor() {
    String id = state.editingId ?: "new"
    Map existing = id == "new" ? null : (state.codes ?: [:])[id] as Map
    Map c = [
        id       : existing?.id ?: "c" + now(),
        name     : (settings.e_name ?: "").trim(),
        pin      : existing?.pin,
        slot     : existing?.slot,
        lockIds  : ((settings.e_locks ?: []) as List).collect { it as String },
        mode     : modeFromWhen(settings.e_mode as String),
        scheduleId: (settings.e_mode as String)?.startsWith("s:") ? (settings.e_mode as String).substring(2) : null,
        notifyOnUse: settings.e_notifyOnUse == true,
        enabled  : settings.e_enabled != false,
        startDate: settings.e_startDate ?: null,
        endDate  : settings.e_endDate ?: null,
        windows  : []
    ]
    if (c.mode == "scheduled" && !c.scheduleId) c.windows = windowsFromInputs("e_", (settings.e_winCount ?: 1) as int)
    String pinPlain = settings.e_pin ? (settings.e_pin as String).trim() : null
    return [c, pinPlain]
}

Map lockCodeLengths() {
    Map out = [:]
    (settings.locks ?: []).each { l ->
        def v = l.currentValue("codeLength")
        if (v) out[l.id as String] = v as Integer
    }
    return out
}

/** Slots on any of these locks that hold a code this app does not own. */
Set foreignSlots(List lockIds) {
    Set out = [] as Set
    (lockIds ?: []).each { lid ->
        def l = lockById(lid as String)
        if (!l) return
        Set mine = ownedSlots(lid as String)
        parseLockCodes(l.currentValue("lockCodes") as String).keySet().each { k -> if (!mine.contains(k as int)) out << (k as int) }
    }
    return out
}

/** lockId -> PINs on that lock in slots this app does not own. */
Map foreignPins() {
    Map out = [:]
    (settings.locks ?: []).each { l ->
        String lid = l.id as String
        Set mine = ownedSlots(lid)
        out[lid] = parseLockCodes(l.currentValue("lockCodes") as String).findAll { k, v -> !mine.contains(k as int) }.collect { k, v -> v?.code as String }
    }
    return out
}

def saveFromEditor() {
    List built = codeFromEditor()
    Map c = built[0] as Map
    String pinPlain = built[1] as String
    Map codes = state.codes ?: [:]
    List errs = validateCode(c, pinPlain, codes, lockCodeLengths(), foreignPins())
    if (c.slot == null) {
        Integer s = firstFreeSlot(codes, slotFirst(), slotLast(), c.id as String, foreignSlots(c.lockIds as List))
        if (s == null) errs << "No free slot left in the reserved range ${slotFirst()}-${slotLast()}."
        c.slot = s
    }
    if (errs) {
        state.editErrors = errs
        state.editSaved = false
        return
    }
    if (pinPlain != null) c.pin = encrypt(pinPlain)
    codes[c.id] = c
    state.codes = codes
    app.removeSetting("e_pin")
    state.editingId = c.id
    state.editErrors = []
    state.editSaved = true
    addLog("app", "Saved ${c.name} (slot ${c.slot}, ${scheduleText(c)})")
    sync("code saved")
}

def turnOn(String id) {
    Map codes = state.codes ?: [:]
    Map c = codes[id] as Map
    if (!c) return
    String pin = pinOf(c.pin as String)
    Map clash = codes.values().find { Map o ->
        o.id != c.id && !isTurnedOff(o) && (o.lockIds ?: []).any { (c.lockIds ?: []).contains(it) } && pin && pinOf(o.pin as String) == pin
    } as Map
    boolean foreign = pin && (c.lockIds ?: []).any { lid -> ((foreignPins()[lid as String] ?: []) as List).contains(pin) }
    if (clash || foreign) {
        setNotice("Not turned on: ${c.name} has the same PIN as ${clash ? clash.name : 'a code on the lock this app does not manage'}. Change one of the PINs first.", true)
        return
    }
    c.enabled = true
    if (c.mode == "disabled") c.mode = "always"
    state.codes = codes
    addLog("app", "Turned on ${c.name} (${scheduleText(c)})")
    sync("code turned on")
}

def notifyOnEveryCode() {
    Map codes = state.codes ?: [:]
    codes.values().each { it.notifyOnUse = true }
    state.codes = codes
    // An editor already open on a code would otherwise write its old "off" back on Save.
    if (state.editingId && state.editingId != "new" && codes[state.editingId as String]) app.updateSetting("e_notifyOnUse", [type: "bool", value: true])
    setNotice("Notify on use is on for all ${codes.size()} codes. Turn it off per code on its edit page.", false)
    addLog("app", "Notify on use turned on for ${codes.size()} codes")
}

/**
 * A short notice for the list and Settings pages. It lasts 15 s rather than one draw, because the
 * hub may draw a page twice in a row. Text is HTML-escaped when drawn.
 */
def setNotice(String text, boolean error) {
    state.notice = [text: text, error: error, at: now()]
}

def noticeSection() {
    Map n = state.notice as Map
    if (!n || now() - ((n.at ?: 0) as long) >= 15000L) return
    String style = n.error ? "background:rgba(229,57,53,0.18);border-left:4px solid #e53935;color:#e53935" : "background:rgba(46,125,50,0.2);border-left:4px solid #2e7d32"
    section { paragraph "<div style='${style};padding:6px 10px'><b>${htmlEscape(n.text as String)}</b></div>" }
}

def turnOff(String id) {
    Map codes = state.codes ?: [:]
    Map c = codes[id] as Map
    if (!c) return
    c.enabled = false
    state.codes = codes
    addLog("app", "Turned off ${c.name}")
    sync("code turned off")
}

def deleteFromEditor() {
    String id = state.editingId
    Map codes = state.codes ?: [:]
    Map c = codes.remove(id) as Map
    state.codes = codes
    if (c) addLog("app", "Deleted ${c.name} (slot ${c.slot})")
    loadIntoEditor("new")
    // Hubitat cannot change page after a button, so the editor draws the Active list instead
    // until the next Add or Edit link opens an editor.
    state.showListInEditor = true
    sync("code deleted")
    if (c) setNotice("Deleted ${c.name}.", false)     // after the sync, which can be slow
}

/**
 * Save buttons only mark a save as pending. Clicking Save while still in a text box makes the
 * hub UI send the click (/installedapp/btn) before the typed values (/installedapp/update/json),
 * so the handler would see empty fields. The save runs on the redraw that follows the values,
 * or from a short timer if no redraw comes.
 */
void requestSave(String kind) {
    state.pendingSave = kind
    runIn(3, "flushPendingSave")
}

void flushPendingSave() {
    String kind = state.pendingSave
    if (!kind) return
    state.pendingSave = null
    if (kind == "code") saveFromEditor()
    else if (kind == "schedule") saveSchedule()
    else if (kind == "import") importCodes()
}

def appButtonHandler(String btn) {
    if (btn == "btnShowPin") state.revealPinId = state.revealPinId == state.editingId ? null : state.editingId
    else if (btn == "btnRetry") { state.failed = [:]; runHealthCheck(true); sync("retry now") }
    else if (btn.startsWith("btnShowPins_")) {
        String page = btn.substring("btnShowPins_".length())
        state.revealPage = state.revealPage == page ? null : page
    }
    else if (btn.startsWith("btnOn_")) turnOn(btn.substring("btnOn_".length()))
    else if (btn.startsWith("btnOff_")) turnOff(btn.substring("btnOff_".length()))
    else if (btn == "btnSave") requestSave("code")
    else if (btn == "btnDelete") deleteFromEditor()
    else if (btn == "btnSchedSave") requestSave("schedule")
    else if (btn == "btnImport") requestSave("import")
    else if (btn == "btnNotifyAll") notifyOnEveryCode()
    else if (btn == "btnSchedDelete") deleteSchedule()
}
