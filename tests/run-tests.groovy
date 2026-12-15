/**
 * Test runner for apps/AdvancedLockCodeManager.groovy.
 *
 * Loads the app script on a stub of the Hubitat app sandbox (HubitatAppBase below), then runs
 * plain assert-based tests. No external libraries, so it runs offline with Groovy 2.5.
 *
 *   powershell -File scripts\test.ps1
 */

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.time.ZoneId
import java.time.ZonedDateTime
import org.codehaus.groovy.control.CompilerConfiguration

// ------------------------------------------------------------------------------------
// Hubitat sandbox stub
// ------------------------------------------------------------------------------------

abstract class HubitatAppBase extends Script {
    Map state = [:]
    Map settings = [:]
    long clock = 0L
    List logs = []
    List scheduled = []
    List subscriptions = []
    List rendered = []
    Map location = [timeZone: TimeZone.getTimeZone("America/Los_Angeles")]
    Map log = [
        debug: { m -> logs << "DEBUG " + m },
        info : { m -> logs << "INFO " + m },
        warn : { m -> logs << "WARN " + m },
        error: { m -> logs << "ERROR " + m }
    ]
    Map app = [
        updateSetting: { String k, v -> settings[k] = (v instanceof Map ? v.value : v) },
        removeSetting: { String k -> settings.remove(k) }
    ]

    long now() { clock }

    /** Script.setProperty writes to the binding; tests need `app.clock = x` to set the real field. */
    void setProperty(String name, Object v) {
        if (this.metaClass.hasProperty(this, name)) this.metaClass.setProperty(this, name, v)
        else super.setProperty(name, v)
    }
    String encrypt(String s) { s == null ? null : "ENC:" + s.reverse() }
    int decryptCalls = 0
    String decrypt(String s) { decryptCalls++; if (s == "UNREADABLE") return null; s?.startsWith("ENC:") ? s.substring(4).reverse() : s }

    def definition(Map m) {}
    def preferences(Closure c) {}
    def page(Map m) {}
    def subscribe(Object... a) { subscriptions << a.toList() }
    def unsubscribe() { subscriptions.clear() }
    def unschedule() { scheduled.clear() }
    def runEvery15Minutes(String h) { scheduled << [every15: h] }
    def schedule(String cron, String h) { scheduled << [cron: cron, handler: h] }
    def runOnce(Date d, String h, Map o = [:]) { scheduled.removeAll { it.handler == h }; scheduled << [at: d.time, handler: h] }
    def runIn(Number sec, String h, Map o = [:]) { scheduled.removeAll { it.handler == h }; scheduled << [at: clock + sec * 1000L, handler: h] }

    def dynamicPage(Map m, Closure c) { rendered << "page:" + m.name; c.call(); return m.name }
    def section(Closure c) { c.call() }
    def section(String t, Closure c) { c.call() }
    def section(Map m, String t, Closure c) { c.call() }
    def paragraph(Object t) { rendered << t.toString() }
    Map hrefParams = [:]   // href name -> params, so a test can "click" a link exactly as rendered
    def href(Map m) { rendered << ("href:" + m.title + " | " + (m.description ?: "")); if (m.name) hrefParams[m.name] = m.params }
    def input(Map m) { rendered << "input:" + m.name }
    def input(String n, String t) { rendered << "input:" + n }
    def input(Map m, String n, String t) { rendered << "input:" + n }

    /** Hubitat persists state as JSON between executions: integer map keys come back as strings. */
    void persist() { state = new JsonSlurper().parseText(JsonOutput.toJson(state)) as Map }
}

class FakeLock {
    String id
    String displayName
    Map slots = [:]          // slot(String) -> [name:, code:]
    List commands = []
    def app
    boolean autoRespond = true

    def currentValue(String attr) {
        if (attr == "lockCodes") return JsonOutput.toJson(slots)
        return null
    }
    def setCode(int slot, String pin, String name) {
        commands << [op: "set", slot: slot]
        if (autoRespond) { slots[slot as String] = [code: pin, name: name]; fire("added") }
    }
    def deleteCode(int slot) {
        commands << [op: "delete", slot: slot]
        if (autoRespond) { slots.remove(slot as String); fire("deleted") }
    }
    def getCodes() { commands << [op: "getCodes"] }
    void fire(String value) { app.codeChangedHandler([device: this, value: value]); app.persist() }
}

def loadApp() {
    def cfg = new CompilerConfiguration()
    cfg.scriptBaseClass = HubitatAppBase.name
    def shell = new GroovyShell(this.class.classLoader, new Binding(), cfg)
    def app = shell.parse(new File(args[0]))
    app.run()
    return app
}

// ------------------------------------------------------------------------------------
// Tiny test framework
// ------------------------------------------------------------------------------------

int passed = 0
List failures = []
def test = { String name, Closure body ->
    try {
        body.call(loadApp())
        passed++
    } catch (Throwable t) {
        failures << "FAIL ${name}: ${t.message?.readLines()?.take(12)?.join('\n    ')}"
        if (System.getenv("TEST_TRACE")) t.stackTrace.take(14).each { println "    at ${it}" }
    }
}

ZoneId LA = ZoneId.of("America/Los_Angeles")
def at = { int y, int mo, int d, int h, int mi -> ZonedDateTime.of(y, mo, d, h, mi, 0, 0, LA).toInstant().toEpochMilli() }
// 2027-01-04 is a Monday.
def MON = { int h, int m -> at(2027, 1, 4, h, m) }
def weekday = [id: "a", name: "Cleaner", slot: 100, lockIds: ["1"], mode: "scheduled",
               windows: [[days: ["1", "2", "3", "4", "5"], start: "08:00", end: "17:00"]]]
def overnight = [id: "b", name: "Night", slot: 101, lockIds: ["1"], mode: "scheduled",
                 windows: [[days: ["5"], start: "22:00", end: "06:00"]]]

// ------------------------------------------------------------------------------------
// Schedule logic
// ------------------------------------------------------------------------------------

test("weekday window opens at start and closes at end") { app ->
    assert !app.isCodeActive(weekday, MON(7, 59), LA)
    assert app.isCodeActive(weekday, MON(8, 0), LA)
    assert app.isCodeActive(weekday, MON(16, 59), LA)
    assert !app.isCodeActive(weekday, MON(17, 0), LA)
    assert !app.isCodeActive(weekday, at(2027, 1, 9, 10, 0), LA)   // Saturday
}

test("overnight window runs past midnight into the next day") { app ->
    assert app.isCodeActive(overnight, at(2027, 1, 8, 23, 0), LA)   // Fri 23:00
    assert app.isCodeActive(overnight, at(2027, 1, 9, 5, 59), LA)   // Sat 05:59
    assert !app.isCodeActive(overnight, at(2027, 1, 9, 6, 0), LA)   // Sat 06:00
    assert !app.isCodeActive(overnight, at(2027, 1, 7, 23, 0), LA)  // Thu 23:00
    assert !app.isCodeActive(overnight, at(2027, 1, 8, 5, 0), LA)   // Fri 05:00 (Thu not selected)
}

test("start equal to end means all day") { app ->
    Map c = [mode: "scheduled", windows: [[days: ["1"], start: "00:00", end: "00:00"]]]
    assert app.isCodeActive(c, MON(0, 0), LA)
    assert app.isCodeActive(c, MON(23, 59), LA)
    assert !app.isCodeActive(c, at(2027, 1, 5, 0, 0), LA)
}

test("multiple windows per code") { app ->
    Map c = [mode: "scheduled", windows: [[days: ["1"], start: "08:00", end: "10:00"], [days: ["6"], start: "13:00", end: "17:00"]]]
    assert app.isCodeActive(c, MON(9, 0), LA)
    assert !app.isCodeActive(c, MON(12, 0), LA)
    assert app.isCodeActive(c, at(2027, 1, 9, 14, 0), LA)
}

test("date range is inclusive of both dates") { app ->
    Map c = [mode: "always", startDate: "2027-01-04", endDate: "2027-01-05"]
    assert !app.isCodeActive(c, at(2027, 1, 3, 23, 59), LA)
    assert app.isCodeActive(c, MON(0, 0), LA)
    assert app.isCodeActive(c, at(2027, 1, 5, 23, 59), LA)
    assert !app.isCodeActive(c, at(2027, 1, 6, 0, 0), LA)
}

test("disabled is never active, always-on always is") { app ->
    assert !app.isCodeActive([mode: "disabled"], MON(9, 0), LA)
    assert app.isCodeActive([mode: "always"], MON(3, 0), LA)
}

test("next change is the window end while open, the next start while closed") { app ->
    assert app.nextChange(weekday, MON(9, 0), LA) == MON(17, 0)
    assert app.nextChange(weekday, MON(18, 0), LA) == at(2027, 1, 5, 8, 0)
    assert app.nextChange(weekday, at(2027, 1, 8, 18, 0), LA) == at(2027, 1, 11, 8, 0)  // Fri evening -> Mon
    assert app.nextChange([mode: "always"], MON(9, 0), LA) == null
    assert app.nextChange([mode: "always", endDate: "2027-01-04"], MON(9, 0), LA) == at(2027, 1, 5, 0, 0)
}

test("next change is correct across the spring-forward DST change") { app ->
    Map daily = [mode: "scheduled", windows: [[days: ["1", "2", "3", "4", "5", "6", "7"], start: "09:00", end: "17:00"]]]
    long satEvening = ZonedDateTime.of(2026, 3, 7, 18, 0, 0, 0, LA).toInstant().toEpochMilli()
    assert app.nextChange(daily, satEvening, LA) == ZonedDateTime.of(2026, 3, 8, 9, 0, 0, 0, LA).toInstant().toEpochMilli()
}

test("next tick is the earliest boundary across codes") { app ->
    Map codes = [a: weekday, b: overnight, c: [mode: "always"], d: [mode: "disabled"]]
    assert app.nextTick(codes, MON(9, 0), LA) == MON(17, 0)
    assert app.nextTick([c: [mode: "always"]], MON(9, 0), LA) == null
}

// ------------------------------------------------------------------------------------
// Lock contents
// ------------------------------------------------------------------------------------

test("lockCodes parses the Generic Z-Wave Lock shape seen on the real hub") { app ->
    // Shape recorded from the Front Door Lock on 2026-12-11 (values replaced).
    Map m = app.parseLockCodes('{"11":{"code":"1111","name":"A"},"18":{"name":"B","code":"2222"}}')
    assert m.keySet() == [11, 18] as Set
    assert m[18].code == "2222"
    assert app.parseLockCodes(null) == [:]
    assert app.parseLockCodes(app.encrypt('{"5":{"code":"1234","name":"E"}}'))[5].name == "E"
}

test("plan adds missing, fixes wrong PIN, deletes only owned slots in range") { app ->
    Map current = [100: [code: "1111"], 101: [code: "9999"], 102: [code: "3333"], 103: [code: "4444"], 5: [code: "5555"]]
    List a = app.planActions([100: "1111", 101: "2222", 104: "5555"], current, 100, 149, [100, 101, 102, 104] as Set)
    assert a.contains([op: "set", slot: 101])        // wrong PIN
    assert a.contains([op: "set", slot: 104])        // missing
    assert a.contains([op: "delete", slot: 102])     // owned, no longer wanted
    assert !a.any { it.slot == 100 }                 // already right
    assert !a.any { it.slot == 103 }                 // in range but not ours: left alone
    assert !a.any { it.slot == 5 }                   // outside range
}

test("a PIN the driver hides does not cause endless re-sends") { app ->
    assert app.planActions([100: "1111"], [100: [code: "****"]], 100, 149, [100] as Set) == []
}

// ------------------------------------------------------------------------------------
// Validation
// ------------------------------------------------------------------------------------

test("validation catches duplicates, bad PINs, empty schedules and reversed dates") { app ->
    Map other = [id: "x", name: "Other", pin: app.encrypt("1234"), lockIds: ["1"], mode: "always"]
    Map c = [id: "new1", name: "Guest", lockIds: ["1"], mode: "scheduled", windows: []]
    List errs = app.validateCode(c, "1234", [x: other], [:], [:])
    assert errs.any { it.contains("Other") }
    assert errs.any { it.contains("at least one window") }
    assert app.validateCode(c + [mode: "always"], "12", [:], [:], [:]).any { it.contains("4 to 8") }
    assert app.validateCode(c + [mode: "always"], "12345", [:], ["1": 4], [:]).any { it.contains("4-digit") }
    assert app.validateCode(c + [mode: "always"], "5555", [:], [:], ["1": ["5555"]]).any { it.contains("does not manage") }
    assert app.validateCode(c + [mode: "always", startDate: "2027-01-05", endDate: "2027-01-04"], "5555", [:], [:], [:]).any { it.contains("before start") }
    assert app.validateCode(c + [mode: "always"], "5555", [x: other], [:], [:]) == []
}

// ------------------------------------------------------------------------------------
// End to end on a fake lock
// ------------------------------------------------------------------------------------

def setup = { app, Map lockOpts = [:] ->
    FakeLock lock = new FakeLock([id: "1", displayName: "Front Door", app: app] + lockOpts)
    lock.slots["3"] = [code: "7777", name: "Master"]
    app.settings.locks = [lock]
    app.settings.notifyDevices = [[deviceNotification: { m -> app.logs << "NOTIFY " + m }]]
    app.clock = MON(7, 0)
    app.state.codes = [a: weekday + [pin: app.encrypt("4321")]]
    app.initialize()
    app.persist()
    return lock
}

test("code is added when its window opens and deleted when it closes") { app ->
    FakeLock lock = setup(app)
    assert lock.commands == []
    assert app.scheduled.find { it.handler == "tick" }.at == MON(8, 0)

    app.clock = MON(8, 0); app.tick(); app.persist()
    assert lock.commands == [[op: "set", slot: 100]]
    assert lock.slots["100"].code == "4321"
    assert app.state.inflight == [:]
    assert app.state.owned["1"] == [100]

    app.clock = MON(17, 0); app.tick(); app.persist()
    assert lock.commands.last() == [op: "delete", slot: 100]
    assert !lock.slots.containsKey("100")
    assert lock.slots.containsKey("3")                  // master code untouched
    assert app.state.log.any { it.msg.contains("Deleted Cleaner") }
}

test("reconcile after a hub outage deletes a code whose window closed") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(8, 0); app.tick(); app.persist()
    // Hub is down at 17:00; it comes back at 19:00.
    app.clock = MON(19, 0); app.systemStartHandler([:]); app.persist()
    assert !lock.slots.containsKey("100")
}

test("reconcile restores a code removed from the lock behind the app's back") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(8, 0); app.tick(); app.persist()
    lock.slots.remove("100")
    app.clock = MON(8, 15); app.reconcile(); app.persist()
    assert lock.slots["100"].code == "4321"
}

test("a failing lock is retried 3 times, then the owner is notified, and no PIN is ever logged") { app ->
    FakeLock lock = setup(app, [autoRespond: false])
    app.settings.logEnable = true
    app.clock = MON(8, 0); app.tick(); app.persist()
    assert lock.commands.size() == 1
    lock.fire("failed")
    assert lock.commands.size() == 2
    lock.fire("failed")
    assert lock.commands.size() == 3
    lock.fire("failed")
    assert lock.commands.size() == 3
    assert app.logs.any { it.startsWith("NOTIFY") && it.contains("Cleaner") }
    assert app.state.inflight == [:]
    assert !app.logs.any { it.contains("4321") }
    assert !app.state.log.any { it.msg.contains("4321") }
}

test("no confirmation within the timeout triggers a resend") { app ->
    FakeLock lock = setup(app, [autoRespond: false])
    app.clock = MON(8, 0); app.tick(); app.persist()
    app.clock = MON(8, 0) + 46000L; app.checkInflight(); app.persist()
    assert lock.commands.size() == 2
    // The lock finally takes it; the next check confirms.
    lock.slots["100"] = [code: "4321", name: "Cleaner"]
    app.lockCodesHandler([device: lock]); app.persist()
    assert app.state.inflight == [:]
}

test("commands to one lock go one at a time") { app ->
    FakeLock lock = setup(app, [autoRespond: false])
    app.state.codes.b = [id: "b", name: "Second", slot: 101, lockIds: ["1"], mode: "always", pin: app.encrypt("8642")]
    app.clock = MON(8, 0); app.tick(); app.persist()
    assert lock.commands.size() == 1
    lock.slots[lock.commands[0].slot as String] = [code: lock.commands[0].slot == 100 ? "4321" : "8642", name: "x"]
    lock.fire("added")
    assert lock.commands.size() == 2
}

test("deleting a code removes it from the lock even though it is no longer in the app") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(9, 0); app.tick(); app.persist()
    assert lock.slots.containsKey("100")
    app.state.editingId = "a"
    app.deleteFromEditor(); app.persist()
    assert !lock.slots.containsKey("100")
}

test("a code set outside the app inside the range is never deleted") { app ->
    FakeLock lock = setup(app)
    lock.slots["120"] = [code: "1357", name: "Set elsewhere"]
    app.clock = MON(9, 0); app.reconcile(); app.persist()
    assert lock.slots.containsKey("120")
}

// ------------------------------------------------------------------------------------
// Editor and pages
// ------------------------------------------------------------------------------------

test("add a code through the editor: slot assigned, PIN encrypted, page shows no PIN") { app ->
    FakeLock lock = setup(app)
    app.state.codes = [:]
    app.editPage([id: "new"])
    app.settings.e_name = "Guest"
    app.settings.e_pin = "2468"
    app.settings.e_locks = ["1"]
    app.settings.e_mode = "scheduled"
    app.settings.e_winCount = 1
    app.settings.e_w0_days = ["1"]
    app.settings.e_w0_start = "2027-01-04T08:30:00.000-0800"
    app.settings.e_w0_end = "2027-01-04T09:30:00.000-0800"
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert app.state.editErrors == []
    Map saved = app.state.codes.values().first()
    assert saved.slot == 100
    assert saved.pin != "2468" && app.decrypt(saved.pin) == "2468"
    assert saved.windows == [[days: ["1"], start: "08:30", end: "09:30"]]
    assert app.settings.e_pin == null
    app.clock = MON(8, 30); app.tick(); app.persist()
    assert lock.slots["100"].code == "2468"
    app.rendered.clear()
    app.activePage()
    assert app.rendered.any { it.contains("Guest") }
    assert !app.rendered.any { it.contains("2468") }
}

test("editing loads the stored code and a blank PIN keeps the old one") { app ->
    setup(app)
    app.editPage([id: "a"])
    assert app.settings.e_name == "Cleaner"
    assert app.settings.e_w0_start.toString().contains("T08:00")
    app.settings.e_name = "Cleaner 2"
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert app.state.codes.a.name == "Cleaner 2"
    assert app.decrypt(app.state.codes.a.pin) == "4321"
}

test("editor shows errors instead of saving a bad code") { app ->
    setup(app)
    app.editPage([id: "new"])
    app.settings.e_name = ""
    app.appButtonHandler("btnSave"); app.editPage([:])
    assert app.state.editErrors.any { it.contains("Name") }
    assert app.state.codes.size() == 1
}

test("Save works when Hubitat sends the typed values after the button click") { app ->
    // Bug 2026-12-11: clicking Save while still in the Name or PIN box makes the hub UI POST
    // /installedapp/btn before /installedapp/update/json, so the handler saw empty fields.
    setup(app)
    app.state.codes = [:]
    app.editPage([id: "new", n: "1"])
    app.appButtonHandler("btnSave")        // the click arrives first, fields still empty
    assert app.state.codes.size() == 0
    assert !app.state.editErrors
    app.settings.e_name = "Guest"           // then the typed values
    app.settings.e_pin = "2468"
    app.rendered.clear()
    app.editPage([id: "new", n: "1"])      // then the hub redraws the page
    app.persist()
    assert app.state.editErrors == []
    assert app.state.codes.values()*.name == ["Guest"]
    assert app.rendered.any { it.contains("Saved") }
}

test("a pending Save still runs if the hub never redraws the page") { app ->
    setup(app)
    app.state.codes = [:]
    app.editPage([id: "new", n: "1"])
    app.settings.e_name = "Guest"
    app.settings.e_pin = "2468"
    app.appButtonHandler("btnSave")
    app.flushPendingSave(); app.persist()
    assert app.state.codes.values()*.name == ["Guest"]
    app.flushPendingSave()                  // a second run does nothing
    assert app.state.codes.size() == 1
}

test("schedule Save also waits for the typed values") { app ->
    setup(app)
    app.scheduleEditPage([id: "new", n: "1"])
    app.appButtonHandler("btnSchedSave")
    app.settings.s_name = "Weekdays"
    app.settings.s_winCount = 1
    app.settings.s_w0_days = ["1", "2", "3", "4", "5"]
    app.settings.s_w0_start = "2027-01-04T09:00:00.000-0800"
    app.settings.s_w0_end = "2027-01-04T17:00:00.000-0800"
    app.scheduleEditPage([id: "new", n: "1"]); app.persist()
    assert app.state.schedules.values()*.name.contains("Weekdays")
}

test("status reads 'works until 7:00 PM today', not 'until <date>'") { app ->
    // 2026-12-11: "Daytime - until Fri Dec 11, 7:00 PM" read like an end date for the code.
    setup(app)
    app.state.codes = [:]
    app.initialize()
    String day = app.state.schedules.keySet().first()
    app.state.codes.d = [id: "d", name: "Day", slot: 100, lockIds: ["1"], mode: "scheduled", scheduleId: day, windows: [], pin: app.encrypt("5551")]
    app.state.codes.a = [id: "a", name: "Always", slot: 101, lockIds: ["1"], mode: "always", windows: [], pin: app.encrypt("5552")]
    app.persist()
    app.clock = MON(9, 0)
    app.rendered.clear(); app.activePage([:])
    String day1 = app.rendered.find { it.startsWith("href:<b>Day</b>") }
    String alw = app.rendered.find { it.startsWith("href:<b>Always</b>") }
    assert day1.contains("works until 7:00 PM today") && !day1.contains("until Mon")
    assert !alw.contains("no end") && !alw.contains("until")
    app.clock = MON(20, 0)
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.find { it.startsWith("href:<b>Day</b>") }.contains("works from 8:00 AM tomorrow")
    assert app.whenText(MON(9, 0) + 3L * 86400000L, MON(9, 0)) == "Thu Jan 7, 9:00 AM"
    assert app.whenText(MON(19, 0), MON(9, 0)) == "7:00 PM today"
}

test("Active means turned on, even outside its hours; Inactive means turned off") { app ->
    // 2026-12-11 product rule: a Daytime code at 8 PM is still Active (its PIN just does not
    // work right now). Inactive is only for codes someone turned off.
    setup(app)
    app.state.codes = [:]
    app.initialize()
    String day = app.state.schedules.keySet().first()
    app.state.codes.d = [id: "d", name: "Day", slot: 100, lockIds: ["1"], mode: "scheduled", scheduleId: day, windows: [], pin: app.encrypt("5551")]
    app.state.codes.o = [id: "o", name: "Off", slot: 101, lockIds: ["1"], mode: "scheduled", scheduleId: day, enabled: false, windows: [], pin: app.encrypt("5552")]
    app.state.codes.l = [id: "l", name: "Legacy", slot: 102, lockIds: ["1"], mode: "disabled", windows: [], pin: app.encrypt("5553")]
    app.persist()
    app.clock = MON(20, 0)
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.startsWith("href:<b>Day</b>") }
    assert !app.rendered.any { it.startsWith("href:<b>Off</b>") || it.startsWith("href:<b>Legacy</b>") }
    app.rendered.clear(); app.inactivePage([:])
    assert !app.rendered.any { it.startsWith("href:<b>Day</b>") }
    assert app.rendered.find { it.startsWith("href:<b>Off</b>") }.contains("turned off")
    assert app.rendered.any { it.startsWith("href:<b>Legacy</b>") }
    assert app.rendered.contains("input:btnOn_o")
    // a turned-off code never works, even inside its hours
    app.clock = MON(9, 0)
    assert !app.isCodeActive(app.state.codes.o, app.clock, LA)
}

test("Turn on brings a code back on its old schedule") { app ->
    setup(app)
    app.state.codes = [:]
    app.initialize()
    String day = app.state.schedules.keySet().first()
    app.state.codes.o = [id: "o", name: "Off", slot: 101, lockIds: ["1"], mode: "scheduled", scheduleId: day, enabled: false, windows: [], pin: app.encrypt("5552")]
    app.state.codes.l = [id: "l", name: "Legacy", slot: 102, lockIds: ["1"], mode: "disabled", windows: [], pin: app.encrypt("5553")]
    app.persist()
    app.appButtonHandler("btnOn_o"); app.appButtonHandler("btnOn_l"); app.persist()
    assert app.state.codes.o.enabled == true && app.state.codes.o.scheduleId == day
    assert app.state.codes.l.enabled == true && app.state.codes.l.mode == "always"
    assert app.state.log.any { it.msg?.contains("Turned on Off") }
}

test("the editor has an on/off switch and When no longer offers Disabled") { app ->
    setup(app)
    app.state.codes = [:]
    app.initialize()
    String day = app.state.schedules.keySet().first()
    app.state.codes.l = [id: "l", name: "Legacy", slot: 102, lockIds: ["1"], mode: "disabled", windows: [], pin: app.encrypt("5553")]
    app.persist()
    assert !app.whenOptions().containsKey("disabled")
    app.editPage([id: "l", n: "1"])
    assert app.settings.e_enabled == false && app.settings.e_mode == "always"
    app.settings.e_mode = "s:" + day
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert app.state.codes.l.enabled == false && app.state.codes.l.scheduleId == day
    app.editPage([id: "new", n: "2"])
    assert app.settings.e_enabled == true
}

test("Turn off on the Active page moves a code to Inactive and off the lock") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(9, 0); app.tick(); app.persist()
    assert lock.slots["100"]?.code == "4321"
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.contains("input:btnOff_a")
    app.appButtonHandler("btnOff_a"); app.persist()
    assert app.state.codes.a.enabled == false
    assert app.state.log.any { it.msg?.contains("Turned off Cleaner") }
    app.tick(); app.persist()
    assert lock.slots["100"] == null
    app.rendered.clear(); app.inactivePage([:])
    assert app.rendered.contains("input:btnOn_a")
    app.appButtonHandler("btnOn_a"); app.tick(); app.persist()
    assert lock.slots["100"]?.code == "4321"
}

test("rows stay short: lock status shows only when it is not as expected") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(7, 0)
    app.rendered.clear(); app.activePage([:])
    String row = app.rendered.find { it.startsWith("href:<b>Cleaner</b>") }
    assert row.contains("works from") && !row.contains("Front Door")      // off hours, off the lock: normal
    app.clock = MON(9, 0); app.tick(); app.persist()
    assert lock.slots["100"]
    app.rendered.clear(); app.activePage([:])
    assert !app.rendered.find { it.startsWith("href:<b>Cleaner</b>") }.contains("Front Door")
}

test("Active rows are green when the PIN works now, darker grey when not") { app ->
    setup(app)
    app.clock = MON(7, 0)
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("_action_href_edit_a|") && it.contains("rgba(128,128,128,0.3)") }
    app.clock = MON(9, 0)
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("_action_href_edit_a|") && it.contains("rgba(46,125,50,0.35)") }
}

def importSetup = { app ->
    FakeLock lock = setup(app)
    app.state.codes = [:]
    lock.slots["11"] = [code: "1111", name: "Guest A"]
    lock.slots["12"] = [code: "1212", name: "guest a"]     // same name, different case
    lock.slots["13"] = [code: "****", name: "Masked"]      // driver hides it: cannot import
    lock.slots["240"] = [code: "2400", name: "Owner"]      // above the range: never offered
    app.persist()
    return lock
}

test("Import lists the lock's codes below the reserved range, all ticked, nothing sent") { app ->
    FakeLock lock = importSetup(app)
    app.importPage([:])
    assert app.rendered.contains("input:i_slots")
    Map opts = app.importOptions()
    assert opts.keySet() == ["1:3", "1:11", "1:12"] as Set            // master in 3 is offered too; you untick it
    assert !opts.containsKey("1:240") && !opts.containsKey("1:13")
    assert app.settings.i_slots as Set == opts.keySet()
    assert lock.commands == []
}

test("Take over adopts codes in place: same slots, same PINs, no lock commands") { app ->
    FakeLock lock = importSetup(app)
    app.importPage([:])
    app.settings.i_slots = ["1:11", "1:12"]
    app.appButtonHandler("btnImport"); app.importPage([:]); app.persist()
    Map a = app.state.codes.values().find { it.slot == 11 }
    Map b = app.state.codes.values().find { it.slot == 12 }
    assert a.name == "Guest A" && app.decrypt(a.pin) == "1111" && a.mode == "always" && a.enabled == true && a.lockIds == ["1"]
    assert b.name == "guest a (slot 12)"
    app.clock = MON(9, 0); app.reconcile(); app.persist()
    assert lock.commands.findAll { it.op != "getCodes" } == []
    assert app.state.log.any { it.msg.contains("Took over Guest A") }
    assert !app.logs.any { it.contains("1111") } && !app.state.log.any { it.msg.contains("1111") }
    // the other codes table no longer lists them
    app.rendered.clear(); app.activePage([:])
    assert !app.rendered.any { it.contains("<td>Guest A</td>") }
    assert app.rendered.any { it.startsWith("href:<b>Guest A</b>") }
}

test("an imported code can be turned off, on, and deleted like any other") { app ->
    FakeLock lock = importSetup(app)
    app.importPage([:])
    app.settings.i_slots = ["1:11"]
    app.appButtonHandler("btnImport"); app.importPage([:]); app.persist()
    String id = app.state.codes.values().find { it.slot == 11 }.id
    app.appButtonHandler("btnOff_" + id); app.persist()
    assert lock.slots["11"] == null
    app.appButtonHandler("btnOn_" + id); app.persist()
    assert lock.slots["11"].code == "1111"
    app.editPage([id: id, n: "1"]); app.appButtonHandler("btnDelete"); app.persist()
    assert lock.slots["11"] == null
    assert lock.slots["12"].code == "1212" && lock.slots["3"].code == "7777"   // untouched
    assert lock.slots["240"].code == "2400"
}

test("Save's result shows right above the Save button, not only at the top") { app ->
    // 2026-12-11: errors were at the top of a long page, so after Save nothing seemed to happen.
    setup(app)
    app.editPage([id: "new", n: "1"])
    app.settings.e_name = "Guest"
    app.appButtonHandler("btnSave"); app.rendered.clear(); app.editPage([:])
    int btn = app.rendered.indexOf("input:btnSave")
    assert app.rendered[btn - 1].contains("Not saved") && app.rendered[btn - 1].contains("PIN is required")
    app.settings.e_pin = "2468"
    app.appButtonHandler("btnSave"); app.rendered.clear(); app.editPage([:])
    btn = app.rendered.indexOf("input:btnSave")
    assert app.rendered[btn - 1].contains("Saved")
    app.scheduleEditPage([id: "new", n: "2"])
    app.appButtonHandler("btnSchedSave"); app.rendered.clear(); app.scheduleEditPage([:])
    btn = app.rendered.indexOf("input:btnSchedSave")
    assert app.rendered[btn - 1].contains("Not saved")
}

test("a sync does not decrypt every PIN again (decrypt takes about 0.5 s each on the hub)") { app ->
    // 2026-12-11: with 20 codes every Turn off took about 11 s, all of it in decrypt().
    setup(app)
    app.clock = MON(9, 0)
    app.reconcile(); app.persist()
    int before = app.decryptCalls
    3.times { app.reconcile(); app.persist() }
    app.rendered.clear(); app.appButtonHandler("btnShowPins_activePage"); app.activePage([:])
    app.validateCode(app.state.codes.a, "9999", app.state.codes, [:], [:])
    assert app.decryptCalls == before
}

test("Active shows a bell on codes set to Notify on use") { app ->
    setup(app)
    app.state.codes.b = [id: "b", name: "Bob", slot: 101, lockIds: ["1"], mode: "always", notifyOnUse: true, pin: app.encrypt("8642")]
    app.persist()
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.find { it.startsWith("href:<b>Bob</b>") }.contains("&#128276;")
    assert !app.rendered.find { it.startsWith("href:<b>Cleaner</b>") }.contains("&#128276;")
}

test("Settings can turn on Notify on use for every code at once") { app ->
    setup(app)
    app.state.codes.b = [id: "b", name: "Bob", slot: 101, lockIds: ["1"], mode: "always", enabled: false, pin: app.encrypt("8642")]
    app.persist()
    app.settingsPage([:])
    assert app.rendered.contains("input:btnNotifyAll")
    app.appButtonHandler("btnNotifyAll"); app.persist()
    assert app.state.codes.values().every { it.notifyOnUse == true }
    assert app.state.log.any { it.msg.contains("Notify on use turned on for 2 codes") }
}

test("Delete takes you back to the Active list, which keeps working until you open an editor") { app ->
    setup(app)
    app.state.codes.b = [id: "b", name: "Bob", slot: 101, lockIds: ["1"], mode: "always", pin: app.encrypt("8642")]
    app.persist()
    app.editPage([id: "b", n: "1"])
    app.appButtonHandler("btnDelete"); app.persist()
    app.rendered.clear(); app.editPage([id: "b", n: "1"])        // the hub's redraw after the button
    assert app.rendered.contains("page:activePage")
    assert app.rendered.any { it.contains("Deleted Bob") }
    assert app.rendered.any { it.startsWith("href:<b>Cleaner</b>") }
    app.appButtonHandler("btnOff_a"); app.rendered.clear(); app.editPage([id: "b", n: "1"])
    assert app.rendered.contains("page:activePage")              // still the list after Turn off
    app.rendered.clear(); app.editPage([id: "new", n: "2"])     // Add code opens the editor again
    assert app.rendered.contains("page:editPage")
}

// ----- Code review fixes, 2026-12-11 -----

test("review 1: a renamed code still notifies, matched by the slot the lock names") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(9, 0); app.tick(); app.persist()
    assert lock.slots["100"].name == "Cleaner"
    app.state.codes.a.name = "Maria (cleaner)"
    app.state.codes.a.notifyOnUse = true
    app.persist()
    app.codeUsedHandler([device: lock, value: "Cleaner"])
    assert app.logs.any { it.startsWith("NOTIFY") && it.contains("Maria (cleaner)") }
    assert app.state.log.any { it.msg == "Unlocked by Maria (cleaner)" }
}

test("review 2: Notify-all is not undone by saving an editor that was already open") { app ->
    setup(app)
    app.editPage([id: "a", n: "1"])
    assert app.settings.e_notifyOnUse == false
    app.appButtonHandler("btnNotifyAll"); app.persist()
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert app.state.codes.a.notifyOnUse == true
}

test("review 3: a PIN that cannot be decrypted is never deleted from the lock") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(9, 0); app.tick(); app.persist()
    assert lock.slots["100"]
    app.state.codes.a.pin = "UNREADABLE"
    app.persist()
    int n = lock.commands.size()
    app.reconcile(); app.persist(); app.reconcile(); app.persist()
    assert lock.slots["100"] && lock.commands.size() == n
    assert app.logs.count { it.startsWith("NOTIFY") && it.contains("could not read") } == 1
}

test("review 4: Turn on refuses a code whose PIN another active code now uses") { app ->
    setup(app)
    app.state.codes.a.enabled = false
    app.state.codes.b = [id: "b", name: "Bob", slot: 101, lockIds: ["1"], mode: "always", pin: app.encrypt("4321")]
    app.persist()
    app.appButtonHandler("btnOn_a"); app.persist()
    assert app.state.codes.a.enabled == false
    app.rendered.clear(); app.inactivePage([:])
    assert app.rendered.any { it.contains("Not turned on") && it.contains("Bob") }
}

test("review 5: the Deleted notice is timed from after the sync, so a slow sync cannot hide it") { app ->
    setup(app)
    app.state.codes.b = [id: "b", name: "Bob", slot: 101, lockIds: ["1"], mode: "always", pin: app.encrypt("8642")]
    app.persist()
    app.editPage([id: "b", n: "1"])
    app.metaClass.sync = { String r -> app.clock += 20000L }      // a 20 s sync
    app.appButtonHandler("btnDelete"); app.persist()
    app.rendered.clear(); app.editPage([id: "b", n: "1"])
    assert app.rendered.any { it.contains("Deleted Bob") }
}

test("review 6: the Notify-all message does not stay on Settings for ever") { app ->
    setup(app)
    app.appButtonHandler("btnNotifyAll"); app.persist()
    app.rendered.clear(); app.settingsPage([:])
    assert app.rendered.any { it.contains("Notify on use is on for all") }
    app.clock += 60000L
    app.rendered.clear(); app.settingsPage([:])
    assert !app.rendered.any { it.contains("Notify on use is on for all") }
}

test("review 7: the in-memory PIN cache drops PINs no code uses any more") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(9, 0); app.tick(); app.persist()
    String old = app.state.codes.a.pin
    assert app.class.PIN_CACHE.containsKey(old)
    app.editPage([id: "a", n: "1"])
    app.settings.e_pin = "9753"
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert !app.class.PIN_CACHE.containsKey(old)
    app.runHealthCheck(false); app.persist()
    app.reconcile(); app.persist()
    assert app.class.PIN_CACHE.keySet().every { k -> app.state.codes.values().any { it.pin == k } }
}

test("review 8: code names are HTML-escaped in rows and notices") { app ->
    setup(app)
    app.state.codes.b = [id: "b", name: "Bob <i>&", slot: 101, lockIds: ["1"], mode: "always", pin: app.encrypt("8642")]
    app.persist()
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("Bob &lt;i&gt;&amp;") } && !app.rendered.any { it.contains("Bob <i>") }
    app.editPage([id: "b", n: "1"]); app.appButtonHandler("btnDelete"); app.persist()
    app.rendered.clear(); app.editPage([id: "b", n: "1"])
    assert app.rendered.any { it.contains("Deleted Bob &lt;i&gt;&amp;") }
}

test("review 9: an encrypted lockCodes value is decrypted once, not on every read") { app ->
    setup(app)
    String raw = app.encrypt('{"5":{"code":"1234","name":"E"}}')
    app.parseLockCodes(raw)
    int n = app.decryptCalls
    5.times { app.parseLockCodes(raw) }
    assert app.decryptCalls == n
}

test("a new code never gets a slot holding a code the app does not manage") { app ->
    FakeLock lock = setup(app)
    app.settings.slotFirst = 1
    app.settings.slotLast = 200
    app.state.codes = [:]
    lock.slots["1"] = [code: "1111", name: "Owner"]
    app.persist()
    app.editPage([id: "new", n: "1"])
    app.settings.e_name = "Guest"
    app.settings.e_pin = "2468"
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert app.state.codes.values().first().slot == 2          // 1 is Owner's, 3 is the master
    app.clock = MON(9, 0); app.reconcile(); app.persist()
    assert lock.slots["1"].code == "1111" && lock.slots["3"].code == "7777"
}

test("Add code is a button beside Show PINs on Active only, not a tab") { app ->
    setup(app)
    app.rendered.clear(); app.activePage([:])
    int add = app.rendered.findIndexOf { it.startsWith("href:+ Add code") }
    int pins = app.rendered.indexOf("input:btnShowPins_activePage")
    assert add >= 0 && Math.abs(add - pins) == 1
    assert app.hrefParams["addCode"].id == "new"
    ["inactivePage", "schedulesPage", "logPage", "settingsPage"].each { pg ->
        app.rendered.clear(); app."$pg"([:])
        assert !app.rendered.any { it.contains("Add code") }
    }
    app.rendered.clear(); app.editPage([id: "a", n: "1"])
    assert !app.rendered.any { it.startsWith("href:Add code") || it.startsWith("href:<b>Add code") }
}

test("every page renders") { app ->
    setup(app)
    app.clock = MON(9, 0)
    ["activePage", "inactivePage", "logPage", "settingsPage"].each { app."$it"() }
    app.editPage([id: "a"])
    assert app.rendered.findAll { it.startsWith("page:") }.size() == 5
}

test("the editor survives Hubitat re-sending the page params after Save") { app ->
    // Bug 2026-12-11: Hubitat calls editPage([id: "new"]) again after every button press or
    // submitOnChange, which reset the form and wiped the errors, so Save looked like it did nothing.
    setup(app)
    app.state.codes = [:]
    app.editPage([id: "new"])
    app.settings.e_name = "Guest"
    app.settings.e_pin = "12"            // too short
    app.settings.e_locks = ["1"]
    app.settings.e_mode = "always"
    app.appButtonHandler("btnSave"); app.editPage([:])
    app.rendered.clear()
    app.editPage([id: "new"])            // the hub's re-render
    assert app.settings.e_name == "Guest"
    assert app.rendered.any { it.contains("4 to 8 digits") }
    app.settings.e_pin = "2468"
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    app.rendered.clear()
    app.editPage([id: "new"])
    assert app.state.codes.size() == 1
    assert app.rendered.any { it.contains("Saved") }
    // Leaving the editor and clicking Add code again gives a blank form.
    app.activePage([:])
    app.editPage(app.hrefParams["addCode"])
    assert !app.settings.e_name
}

test("Show PIN reveals a code's PIN on its edit page until you leave the page") { app ->
    setup(app)
    app.editPage([id: "a"])
    assert !app.rendered.any { it.contains("4321") }
    app.appButtonHandler("btnShowPin")
    app.rendered.clear()
    app.editPage([id: "a"])                       // the hub's re-render after the button
    assert app.rendered.any { it.contains("4321") }
    app.activePage([:])                           // Cleaner is turned on (outside its hours at 07:00)
    app.rendered.clear()
    app.editPage(app.hrefParams["edit_a"])
    assert !app.rendered.any { it.contains("4321") }
    assert !app.logs.any { it.contains("4321") }
}

test("Active page lists other codes on the lock, PINs hidden until Show PINs") { app ->
    FakeLock lock = setup(app)
    lock.slots["7"] = [code: "8080", name: "Old guest"]
    app.clock = MON(9, 0)
    app.activePage([:])
    assert app.rendered.any { it.contains("<td>Old guest</td><td>****</td><td>7</td>") }
    assert !app.rendered.any { it.contains("8080") || it.contains("7777") }
    app.appButtonHandler("btnShowPins_activePage")
    app.rendered.clear()
    app.activePage([:])
    assert app.rendered.any { it.contains("8080") }
    assert app.rendered.any { it.contains("7777") }
    // The app's own code is not listed twice under "other codes".
    assert !app.rendered.any { it.contains("Cleaner") && it.contains("not managed") }
    app.logPage([:])
    app.rendered.clear()
    app.activePage([:])
    assert !app.rendered.any { it.contains("8080") }
    assert !app.logs.any { it.contains("8080") }
}

test("a command stuck without a timer is un-stuck by the 15-minute check, owner told once") { app ->
    // Bug 2026-12-11: after the 3rd try the confirmation timer never fired and the code sat
    // "in flight" forever: no error, no notification, and the 15-minute check could not resend.
    FakeLock lock = setup(app, [autoRespond: false])
    app.clock = MON(8, 0)
    app.state.codes.a.mode = "always"
    app.state.inflight = ["1": [op: "set", slot: 100, codeId: "a", attempts: 3, sentAt: MON(8, 0)]]
    app.persist()
    app.clock = MON(8, 15); app.reconcile(); app.persist()
    assert app.state.inflight == [:]
    assert app.logs.count { it.startsWith("NOTIFY") } == 1
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("FAILED") }
    // Within the hour: no resend, no second notification.
    int sent = lock.commands.size()
    app.clock = MON(8, 30); app.reconcile(); app.persist()
    assert lock.commands.size() == sent
    // After an hour it tries again; this time the lock takes it.
    lock.autoRespond = true
    app.clock = MON(9, 20); app.reconcile(); app.persist()
    assert lock.slots["100"]?.code == "4321"
    assert app.state.log.any { it.msg.contains("after earlier failures") }
    assert app.logs.count { it.startsWith("NOTIFY") } == 1
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.startsWith("href:<b>Cleaner</b>") && it.contains("works") }
    assert !app.rendered.any { it.contains("FAILED") || it.contains("not on the lock") }
}

test("Active page says whether each code is really on the lock") { app ->
    FakeLock lock = setup(app, [autoRespond: false])
    app.clock = MON(9, 0); app.tick(); app.persist()
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("Cleaner") && it.contains("sending (try 1 of 3)") }
    lock.slots["7"] = [code: "8080", name: "Old guest"]
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("<th>Name</th><th>PIN</th><th>Slot</th>") && it.contains("<td>Old guest</td>") }
}

test("the nightly full read of the lock is off unless chosen") { app ->
    setup(app)
    assert !app.scheduled.any { it.handler == "refreshLockCodes" }
    app.settings.nightlyRead = true
    app.updated()
    assert app.scheduled.any { it.handler == "refreshLockCodes" }
}

test("Retry now (or Done) re-sends a failed code at once instead of waiting an hour") { app ->
    FakeLock lock = setup(app, [autoRespond: false])
    app.clock = MON(9, 0); app.tick(); app.persist()
    3.times { lock.fire("failed") }
    assert app.state.failed["1"]["100"]
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.contains("input:btnRetry")
    lock.autoRespond = true
    app.clock = MON(9, 5)
    app.appButtonHandler("btnRetry"); app.persist()
    assert lock.slots["100"]?.code == "4321"
    assert !app.state.failed["1"]?.get("100")
    // Done on the app page (updated) also clears failures.
    app.state.failed = ["1": ["100": [t: MON(9, 5), op: "set", codeId: "a"]]]
    app.updated(); app.persist()
    assert app.state.failed["1"] == [:] || app.state.failed["1"] == null
}

test("Show PINs on Active and Inactive reveals the app's own codes for guest look-ups") { app ->
    setup(app)
    app.state.codes.b = [id: "b", name: "Weekend guest", slot: 101, lockIds: ["1"], mode: "disabled", pin: app.encrypt("1357")]
    app.clock = MON(9, 0); app.tick(); app.persist()
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("Cleaner") && it.contains("PIN ****") }
    app.appButtonHandler("btnShowPins_activePage")
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("Cleaner") && it.contains("PIN 4321") }
    // Moving to Inactive hides them; its own button reveals its codes.
    app.rendered.clear(); app.inactivePage([:])
    assert app.rendered.any { it.contains("Weekend guest") && it.contains("PIN ****") }
    app.appButtonHandler("btnShowPins_inactivePage")
    app.rendered.clear(); app.inactivePage([:])
    assert app.rendered.any { it.contains("Weekend guest") && it.contains("PIN 1357") }
    // Coming back to Active starts hidden again.
    app.rendered.clear(); app.activePage([:])
    assert !app.rendered.any { it.contains("4321") }
    assert !app.logs.any { it.contains("4321") || it.contains("1357") }
}

test("other codes are a Name | PIN | Slot table sorted by name, names escaped") { app ->
    FakeLock lock = setup(app)
    lock.slots["7"] = [code: "8080", name: "zoe"]
    lock.slots["8"] = [code: "8181", name: "Abby <dog walker>"]
    app.clock = MON(7, 0)
    app.appButtonHandler("btnShowPins_activePage")
    app.rendered.clear(); app.activePage([:])
    String table = app.rendered.find { it.contains("<table") }
    assert table
    int a = table.indexOf("Abby"), m = table.indexOf("Master"), z = table.indexOf("zoe")
    assert a >= 0 && a < m && m < z                   // case-insensitive alphabetical
    assert table.contains("<td>Abby &lt;dog walker&gt;</td><td>8181</td><td>8</td>")
    assert !table.contains(" active")
}

test("a new code starts with the lock selected when the app has only one lock") { app ->
    setup(app)
    app.editPage([id: "new"])
    assert app.settings.e_locks == ["1"]
    // With two locks, the user chooses.
    app.settings.locks << new FakeLock(id: "2", displayName: "Back Door", app: app)
    app.activePage([:])
    app.editPage(app.hrefParams["addCode"])
    assert !app.settings.e_locks
}

// ------------------------------------------------------------------------------------
// Notify on use (lock reports the code's name in a lastCodeName event; seen on the hub 2026-12-11)
// ------------------------------------------------------------------------------------

def used = { app, FakeLock lock, String name -> app.codeUsedHandler([device: lock, name: "lastCodeName", value: name]); app.persist() }

test("notify on use sends one notice per code per 10 minutes, only for codes that ask for it") { app ->
    FakeLock lock = setup(app)
    app.state.codes.a.notifyOnUse = true
    app.state.codes.b = [id: "b", name: "Quiet guest", slot: 101, lockIds: ["1"], mode: "always", pin: app.encrypt("1357")]
    app.persist()
    app.clock = MON(9, 0); used(app, lock, "Cleaner")
    assert app.logs.count { it.startsWith("NOTIFY") && it.contains("Cleaner") && it.contains("Front Door") } == 1
    app.clock = MON(9, 5); used(app, lock, "Cleaner")
    assert app.logs.count { it.startsWith("NOTIFY") } == 1
    app.clock = MON(9, 11); used(app, lock, "Cleaner")
    assert app.logs.count { it.startsWith("NOTIFY") } == 2
    used(app, lock, "Quiet guest")
    used(app, lock, "Someone set elsewhere")
    assert app.logs.count { it.startsWith("NOTIFY") } == 2
    assert app.state.log.any { it.msg.contains("Unlocked by Cleaner") }
    assert app.state.log.any { it.msg.contains("Unlocked by Quiet guest") }
}

test("notify on use round-trips through the editor") { app ->
    setup(app)
    app.editPage([id: "a"])
    assert !app.settings.e_notifyOnUse
    app.settings.e_notifyOnUse = true
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert app.state.codes.a.notifyOnUse == true
    app.activePage([:]); assert app.hrefParams["edit_a"]; app.editPage(app.hrefParams["edit_a"])
    assert app.settings.e_notifyOnUse == true
}

test("two codes cannot share a name, so a use notice names the right guest") { app ->
    setup(app)
    Map c = [id: "new1", name: "cleaner", lockIds: ["1"], mode: "always"]
    assert app.validateCode(c, "2468", app.state.codes, [:], [:]).any { it.contains("name") }
}

// ------------------------------------------------------------------------------------
// Daily health check: can the lock still take a code change?
// ------------------------------------------------------------------------------------

test("daily check adds and removes a throwaway code in the reserved check slot when healthy") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(3, 15); app.dailyHealthCheck(); app.persist()
    assert lock.commands.collect { it.op } == ["set", "delete"]
    assert lock.commands.every { it.slot == 149 }
    assert !lock.slots.containsKey("149")
    assert app.state.health["1"].ok == true
    assert !app.logs.any { it.startsWith("NOTIFY") }
    assert !app.state.failed["1"]?.get("149")
}

test("daily check is skipped when the lock confirmed a real change in the last day") { app ->
    FakeLock lock = setup(app)
    app.clock = MON(8, 0); app.tick(); app.persist()
    int n = lock.commands.size()
    app.clock = at(2027, 1, 5, 3, 15); app.dailyHealthCheck(); app.persist()
    assert lock.commands.size() == n
}

test("daily check warns once when the lock stops taking changes, and again when it recovers") { app ->
    FakeLock lock = setup(app, [autoRespond: false])
    app.clock = MON(3, 15); app.dailyHealthCheck(); app.persist()
    3.times { lock.fire("failed") }
    assert app.logs.count { it.startsWith("NOTIFY") && it.contains("not accepting code changes") } == 1
    assert app.state.health["1"].ok == false
    assert !app.state.failed["1"]?.get("149")          // no hourly retries of the check code
    app.rendered.clear(); app.activePage([:])
    assert app.rendered.any { it.contains("not accepting code changes") }
    lock.autoRespond = true
    app.clock = at(2027, 1, 5, 3, 15); app.dailyHealthCheck(); app.persist()
    assert app.state.health["1"].ok == true
    assert app.logs.any { it.startsWith("NOTIFY") && it.contains("working again") }
    assert !lock.slots.containsKey("149")
}

test("codes never get the reserved check slot") { app ->
    assert app.firstFreeSlot([x: [id: "x", slot: 100]], 100, 101, "new") == null
}

test("after a deploy the app re-subscribes and re-schedules by itself on its next run") { app ->
    setup(app)
    app.subscriptions.clear(); app.scheduled.clear()
    app.state.initVersion = "0.0.1"
    app.clock = MON(9, 0); app.reconcile(); app.persist()
    assert app.subscriptions.any { it[1] == "lastCodeName" }
    assert app.scheduled.any { it.handler == "dailyHealthCheck" }
    assert app.state.initVersion == app.APP_VERSION
}

test("editing a code's name and PIN saves even if the hub draws another page in between") { app ->
    // Bug 2026-12-11: renaming "Test XYZ" and changing its PIN did not save. Drawing any other
    // page reset the editor, so the edits were wiped before Save read them.
    FakeLock lock = setup(app)
    app.clock = MON(9, 0); app.tick(); app.persist()
    app.activePage([:])
    Map p = app.hrefParams["edit_a"]
    app.editPage(p)                                   // open Cleaner from the Active list
    app.activePage([:])                               // the hub draws the parent page...
    app.settings.e_name = "Cleaner Ann"               // ...the owner edits...
    app.settings.e_pin = "9753"
    app.editPage(p)                                   // ...and the hub redraws the editor
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    assert app.state.codes.a.name == "Cleaner Ann"
    assert app.decrypt(app.state.codes.a.pin) == "9753"
    assert lock.slots["100"].code == "9753"           // and the new PIN reaches the lock
    // Clicking the same code again later opens it fresh.
    app.settings.e_name = "scratch"
    app.activePage([:])
    app.editPage(app.hrefParams["edit_a"])
    assert app.settings.e_name == "Cleaner Ann"
}

test("a new code starts as Always on") { app ->
    setup(app)
    app.editPage([id: "new"])
    assert app.settings.e_mode == "always"
}

// ------------------------------------------------------------------------------------
// Shared schedules
// ------------------------------------------------------------------------------------

def daytimeId = { app -> app.state.schedules.values().find { it.name == "Daytime" }.id }

test("a Daytime schedule (Mon-Sun 8:00 AM-7:00 PM) is created once and not recreated after deletion") { app ->
    setup(app)
    Map d = app.state.schedules.values().find { it.name == "Daytime" }
    assert d.windows == [[days: ["1", "2", "3", "4", "5", "6", "7"], start: "08:00", end: "19:00"]]
    app.state.schedules = [:]
    app.updated(); app.persist()
    assert app.state.schedules == [:]
}

test("a code on a shared schedule follows it, and editing the schedule moves every code on it") { app ->
    FakeLock lock = setup(app)
    String sid = daytimeId(app)
    app.state.codes.a.windows = []
    app.state.codes.a.scheduleId = sid
    app.persist()
    assert app.isCodeActive(app.state.codes.a, at(2027, 1, 9, 8, 0), LA)        // Saturday too
    assert !app.isCodeActive(app.state.codes.a, MON(19, 0), LA)
    app.clock = MON(19, 30); app.tick(); app.persist()
    assert !lock.slots.containsKey("100")
    // Owner changes Daytime to end at 8 PM in the schedule editor.
    app.schedulesPage([:])
    app.scheduleEditPage(app.hrefParams["sched_" + sid])
    app.settings.s_w0_end = "2027-01-04T20:00:00.000-0800"
    app.appButtonHandler("btnSchedSave"); app.scheduleEditPage([:]); app.persist()
    assert app.state.schedules[sid].windows[0].end == "20:00"
    assert lock.slots["100"]?.code == "4321"                                    // back on at 19:30
}

test("the When choice picks Always on, a schedule, custom hours or Disabled, and reloads") { app ->
    setup(app)
    String sid = daytimeId(app)
    app.editPage([id: "new"])
    assert app.settings.e_mode == "always"
    app.settings.e_name = "Painter"
    app.settings.e_pin = "2468"
    app.settings.e_mode = "s:" + sid
    app.appButtonHandler("btnSave"); app.editPage([:]); app.persist()
    Map c = app.state.codes.values().find { it.name == "Painter" }
    assert c.mode == "scheduled" && c.scheduleId == sid && c.windows == []
    app.inactivePage([:]); app.activePage([:])
    app.editPage(app.hrefParams["edit_" + c.id] ?: [id: c.id, n: "x"])
    assert app.settings.e_mode == "s:" + sid
    app.rendered.clear(); app.inactivePage([:]); app.activePage([:])
    assert app.rendered.any { it.contains("Painter") && it.contains("Daytime") } || app.isCodeActive(c, app.clock, LA)
}

test("a schedule in use cannot be deleted; an unused one can") { app ->
    setup(app)
    String sid = daytimeId(app)
    app.state.codes.a.scheduleId = sid
    app.persist()
    app.schedulesPage([:])
    app.scheduleEditPage(app.hrefParams["sched_" + sid])
    app.appButtonHandler("btnSchedDelete"); app.persist()
    assert app.state.schedules[sid]
    assert app.state.schedEditErrors.any { it.contains("Cleaner") }
    app.state.codes.a.scheduleId = null
    app.persist()
    app.appButtonHandler("btnSchedDelete"); app.persist()
    assert !app.state.schedules[sid]
}

test("add a schedule: name and at least one window required, names unique") { app ->
    setup(app)
    app.schedulesPage([:])
    app.scheduleEditPage(app.hrefParams["nav_newSchedule"])
    app.settings.s_name = "daytime"
    app.appButtonHandler("btnSchedSave"); app.scheduleEditPage([:]); app.persist()
    assert app.state.schedEditErrors.any { it.contains("name") }
    assert app.state.schedEditErrors.any { it.contains("window") }
    app.settings.s_name = "Weekends"
    app.settings.s_w0_days = ["6", "7"]
    app.settings.s_w0_start = "10:00"
    app.settings.s_w0_end = "16:00"
    app.appButtonHandler("btnSchedSave"); app.scheduleEditPage([:]); app.persist()
    assert app.state.schedules.values().any { it.name == "Weekends" && it.windows == [[days: ["6", "7"], start: "10:00", end: "16:00"]] }
}

test("a code whose schedule is missing is never active (fails closed)") { app ->
    setup(app)
    Map c = [mode: "scheduled", scheduleId: "gone", windows: []]
    assert !app.isCodeActive(c, MON(12, 0), LA)
}

test("Active and Inactive lists are alphabetical, ignoring capitals") { app ->
    setup(app)
    app.state.codes = [:]
    ["zed", "Bob", "amy"].eachWithIndex { n, i -> app.state.codes["k" + i] = [id: "k" + i, name: n, slot: 100 + i, lockIds: ["1"], mode: "always", pin: app.encrypt("50" + i + "1")] }
    ["Yan", "carl", "Ann"].eachWithIndex { n, i -> app.state.codes["d" + i] = [id: "d" + i, name: n, slot: 110 + i, lockIds: ["1"], mode: "disabled", pin: app.encrypt("60" + i + "1")] }
    app.persist()
    def order = { List names -> app.rendered.findAll { it.startsWith("href:") }.collect { r -> names.find { r.startsWith("href:<b>" + it + "</b>") } }.findAll { it } }
    app.rendered.clear(); app.activePage([:])
    assert order(["zed", "Bob", "amy"]) == ["amy", "Bob", "zed"]
    app.rendered.clear(); app.inactivePage([:])
    assert order(["Yan", "carl", "Ann"]) == ["Ann", "carl", "Yan"]
}

test("every page accepts the params map Hubitat passes when a nav button is clicked") { app ->
    // Hubitat calls the page method with the href's params (an empty map for plain links).
    // Bug 2026-12-11: activePage() took no argument, so the hub threw "String.call() ... HashMap".
    setup(app)
    app.clock = MON(9, 0)
    ["activePage", "inactivePage", "logPage", "settingsPage", "editPage", "schedulesPage", "scheduleEditPage"].each { app."$it"([:]) }
}

test("Hubitat Package Manager files match the app: version, name, download link") { app ->
    // HPM offers an update only when packageManifest.json's version changes, and installs the
    // file at "location". A stale version or a wrong link means users silently never update.
    def root = new File(args[0]).absoluteFile.parentFile.parentFile
    def json = new groovy.json.JsonSlurper()
    def manifest = json.parse(new File(root, "packageManifest.json"))
    def repo = json.parse(new File(root, "repository.json"))
    def raw = "https://raw.githubusercontent.com/admingfe/hubitat-advanced-lockcodemanager/main/"
    def source = new File(args[0]).text
    assert manifest.version == app.APP_VERSION
    assert manifest.packageName == "Advanced Lock Code Manager"
    assert manifest.communityLink.startsWith("https://community.hubitat.com/t/")
    assert manifest.apps.size() == 1
    assert manifest.apps[0].name == "Advanced Lock Code Manager"
    assert manifest.apps[0].namespace == "gfe"
    assert manifest.apps[0].location == raw + "apps/AdvancedLockCodeManager.groovy"
    assert source.contains('importUrl: "' + manifest.apps[0].location + '"')
    assert manifest.apps[0].id ==~ /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/
    assert repo.packages.size() == 1
    assert repo.packages[0].location == raw + "packageManifest.json"
    assert repo.packages[0].category in ["Control", "Convenience", "Integrations", "Notifications", "Security", "Utility"]
}

// ------------------------------------------------------------------------------------


test("pages read in the hub's dark theme: no opaque light backgrounds, no dark red text") { app ->
    // The dark theme draws text white, so a pale background made it unreadable, and #b00 text is
    // too dark on the dark page (seen in Battery Monitor, 2026-12-14). Use rgba tints and #e53935.
    String src = new File(args[0]).getText("UTF-8")
    assert !(src =~ /background(-color)?:\s*#/)
    ["#fde8e8", "#e3f5e3", "#d9f2d9", "#c8c8c8", "color:#b00", "solid #b00"].each { assert !src.contains(it) }
}

failures.each { println it }
println "${passed} passed, ${failures.size()} failed"
if (failures) System.exit(1)
