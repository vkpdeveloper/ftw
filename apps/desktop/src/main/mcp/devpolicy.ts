// Dev Mode's shell commands: which ones an agent may run on the phone, over a cable or the phone's own debugging lane.
// The same rules as the phone's DevShellPolicy.kt, which checks them again for its own lane.

/** A package name, as Android writes one. */
const PACKAGE = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$/

/** Settings an agent may change for a test: animations and text size. */
export const SETTINGS_PUT = new Set(['window_animation_scale', 'transition_animation_scale', 'animator_duration_scale', 'font_scale'])

/** Test switches that are on or off (0 or 1), each in its own table: show taps, pointer location, don't keep activities. */
export const SETTINGS_SWITCHES = new Map([
  ['show_touches', 'system'],
  ['pointer_location', 'system'],
  ['always_finish_activities', 'global'],
])

/** Display size a test switch may set, in dpi. */
export const DENSITY = { first: 72, last: 1000 }

/** A list of BCP-47 language tags, such as "hi" or "en-US,fr". */
const LOCALES = /^[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*(,[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*)*$/

/** dumpsys services worth reading for a test; others (notifications, accounts) hold the person's own things. */
export const DUMPSYS = new Set(['activity', 'package', 'meminfo', 'gfxinfo', 'window', 'display', 'cpuinfo', 'batterystats', 'procstats', 'jobscheduler', 'alarm', 'battery', 'input'])

const RUN_AS = new Set(['ls', 'cat', 'du', 'stat'])
const LOGCAT_FLAGS = /^(-d|-b|-v|-t|-T|-e|--pid|-s|crash|main|system|events|all|brief|threadtime|time|long|\*:[VDIWEFS]|[A-Za-z0-9_.$-]+:[VDIWEFS]|\d+|--uid)$/

export type Verdict = { ok: true } | { ok: false; why: string }

const no = (why: string): Verdict => ({ ok: false, why })
const yes: Verdict = { ok: true }

/** The package of "pkg" or "pkg/.Activity". */
export const packageOf = (arg: string): string => arg.split('/')[0]

/**
 * Whether [argv] may run. [tests] are the packages Dev Mode tests (installed through it or added in Labs); a command that
 * acts on an app must name one of them.
 */
export function checkCommand(argv: readonly string[], tests: ReadonlySet<string>): Verdict {
  if (!argv.length || argv.some((a) => typeof a !== 'string' || a.length > 2000 || a.includes('\0'))) return no('Give the command as a list of words.')
  const isTest = (arg: string | undefined) => !!arg && tests.has(packageOf(arg))
  const notTest = (arg: string | undefined) => no(`${arg ?? 'That app'} isn't one of Dev Mode's test apps. Install it with dev_install first, or ask the person to add it in Settings > Labs > Dev Mode.`)
  const [cmd, ...rest] = argv
  switch (cmd) {
    case 'getprop':
      return yes
    case 'pidof':
      return rest.length === 1 && isTest(rest[0]) ? yes : notTest(rest[0])
    case 'pm':
      return checkPm(rest, isTest, notTest)
    case 'am':
      return checkAm(rest, isTest, notTest)
    case 'cmd': {
      const [service, ...args] = rest
      if (service === 'package') return checkPm(args, isTest, notTest)
      if (service === 'activity') return checkAm(args, isTest, notTest)
      if (service === 'uimode' && args[0] === 'night' && (args.length === 1 || ['yes', 'no', 'auto'].includes(args[1] ?? ''))) return yes
      if (service === 'appops' && (args[0] === 'get' || args[0] === 'set' || args[0] === 'reset')) return isTest(args[1]) ? yes : notTest(args[1])
      if (service === 'locale' && args[0] === 'set-app-locales') return checkLocales(args.slice(1), isTest, notTest)
      return no(`cmd ${service ?? ''} isn't allowed. Use cmd package, cmd activity, cmd appops, cmd uimode night or cmd locale set-app-locales.`)
    }
    case 'dumpsys': {
      const service = rest[0]
      if (!service || !DUMPSYS.has(service)) return no(`dumpsys ${service ?? ''} isn't allowed. These are: ${[...DUMPSYS].join(', ')}.`)
      // Read only: battery's set/unplug/reset and batterystats --reset change the phone, not a test app.
      if (service === 'battery' && rest.length > 1) return no('dumpsys battery reads the battery; it takes nothing more.')
      const action = rest.slice(1).find((a) => DUMPSYS_ACTIONS.has(a))
      return action ? no(`dumpsys ${service} ${action} changes the phone; only reading is allowed.`) : yes
    }
    case 'settings': {
      const [verb, table, key] = rest
      if (!['global', 'system', 'secure'].includes(table ?? '')) return no('settings needs global, system or secure.')
      if (verb === 'get' && key && rest.length === 3) return yes
      if (verb === 'put' && key && SETTINGS_PUT.has(key) && rest.length === 4 && /^\d+(\.\d+)?$/.test(rest[3] ?? '')) return yes
      if (verb === 'put' && key && SETTINGS_SWITCHES.get(key) === table && rest.length === 4 && (rest[3] === '0' || rest[3] === '1')) return yes
      return no(`Only settings get, settings put for ${[...SETTINGS_PUT].join(', ')}, and 0 or 1 for ${[...SETTINGS_SWITCHES].map(([k, t]) => `${t} ${k}`).join(', ')}, are allowed.`)
    }
    case 'wm': {
      if (rest.length === 1 && ['size', 'density'].includes(rest[0] ?? '')) return yes
      const dpi = rest[1] ?? ''
      if (rest.length === 2 && rest[0] === 'density' && (dpi === 'reset' || (/^\d{1,4}$/.test(dpi) && Number(dpi) >= DENSITY.first && Number(dpi) <= DENSITY.last))) return yes
      return no(`Only wm size and wm density to read them, and wm density ${DENSITY.first} to ${DENSITY.last} or reset.`)
    }
    case 'setprop':
      return rest.length === 2 && rest[0] === 'debug.layout' && (rest[1] === 'true' || rest[1] === 'false') ? yes : no('Only setprop debug.layout true or false is allowed.')
    case 'logcat':
      if (!rest.includes('-d')) return no('logcat needs -d, so it prints what is there and stops.')
      return rest.every((a) => LOGCAT_FLAGS.test(a)) ? yes : no('That logcat option isn\'t allowed.')
    case 'run-as': {
      const [pkg, tool] = rest
      if (!isTest(pkg)) return notTest(pkg)
      return tool && RUN_AS.has(tool) ? yes : no(`run-as can run ${[...RUN_AS].join(', ')}.`)
    }
    case 'monkey': {
      if (rest.some((a) => MONKEY_FILES.has(a))) return no("monkey's package list files, script files and --port aren't allowed; name test apps with -p.")
      const targets = rest.flatMap((a, i) => (a === '-p' ? [rest[i + 1]] : []))
      if (!targets.length) return notTest(undefined)
      const bad = targets.findIndex((t) => !isTest(t))
      return bad >= 0 ? notTest(targets[bad]) : yes
    }
    default:
      return no(`${cmd} isn't allowed. These are: pm, am, cmd, dumpsys, settings, wm, logcat, getprop, setprop, pidof, run-as, monkey. To tap, type or press keys, use the agent's own tools, which leave protected screens to the person.`)
  }
}

type Is = (arg: string | undefined) => boolean
type Not = (arg: string | undefined) => Verdict

/** monkey options that read packages or input from a file or a port, past the -p check. */
const MONKEY_FILES = new Set(['--pkg-whitelist-file', '--pkg-blacklist-file', '--pkg-allowlist-file', '--pkg-blocklist-file', '-f', '--port'])
/** dumpsys arguments that change state rather than read it. */
const DUMPSYS_ACTIONS = new Set(['set', 'unplug', 'reset', '--reset', 'enable', 'disable', '--enable', '--disable', '--write', 'write', 'run', 'clear', '--clear', 'suspend', '--settle'])

/** Options a command takes, by how many values each has. */
interface Options {
  none?: ReadonlySet<string>
  one?: ReadonlySet<string>
  two?: ReadonlySet<string>
}

/** Options of am's intent commands. Anything else, including a trailing intent URI, is refused. */
const INTENT_FLAGS: Options = {
  none: new Set(['-W', '-S', '-D', '--activity-clear-task', '--activity-new-task', '--activity-clear-top', '--activity-single-top', '--activity-no-history', '--activity-reorder-to-front', '--receiver-foreground', '--include-stopped-packages']),
  one: new Set(['-n', '-p', '-a', '-d', '-t', '-c', '-f', '--user', '--esn', '--display']),
  two: new Set(['-e', '--es', '--ei', '--ez', '--el', '--ef', '--eu', '--ecn']),
}
const USER: Options = { one: new Set(['--user']) }

/** An argument list split into its options (with values) and its other words; null when it has an option [options] doesn't know. */
export function parseOptions(args: readonly string[], options: Options): { values: [string, string][]; words: string[] } | null {
  const values: [string, string][] = []
  const words: string[] = []
  for (let i = 0; i < args.length; ) {
    const arg = args[i] as string
    if (options.none?.has(arg)) i += 1
    else if (options.one?.has(arg)) {
      if (i + 1 >= args.length) return null
      values.push([arg, args[i + 1] as string])
      i += 2
    } else if (options.two?.has(arg)) {
      if (i + 2 >= args.length) return null
      values.push([arg, args[i + 1] as string])
      i += 3
    } else if (arg.startsWith('-')) return null
    else {
      words.push(arg)
      i += 1
    }
  }
  return { values, words }
}

/** One app, and optionally words that aren't apps ([extra] says which), after the options. */
function oneApp(args: readonly string[], options: Options, isTest: Is, notTest: Not, extra: (words: string[]) => boolean = (w) => w.length === 0): Verdict {
  const parsed = parseOptions(args, options)
  if (!parsed) return no("That option isn't allowed here.")
  const [app, ...more] = parsed.words
  if (!isTest(app)) return notTest(app)
  return extra(more) ? yes : no('Name one test app, and nothing else.')
}

/** cmd locale set-app-locales: one test app, optionally --user and --locales (none puts back the phone's language). */
function checkLocales(args: readonly string[], isTest: Is, notTest: Not): Verdict {
  const [app, ...rest] = args
  if (!isTest(app)) return notTest(app)
  const parsed = parseOptions(rest, { one: new Set(['--user', '--locales']) })
  if (!parsed) return no('cmd locale set-app-locales takes --user and --locales only.')
  const names = parsed.values.map(([flag]) => flag)
  if (parsed.words.length) return no('Name one test app, and nothing else.')
  if (names.length !== new Set(names).size) return no('Give --user and --locales once each.')
  if (parsed.values.some(([flag, value]) => flag === '--user' && !/^\d{1,6}$/.test(value))) return no('--user takes a number.')
  if (parsed.values.some(([flag, value]) => flag === '--locales' && !LOCALES.test(value))) return no('--locales takes language tags, such as hi or en-US,fr.')
  return yes
}

function checkPm(args: readonly string[], isTest: Is, notTest: Not): Verdict {
  const [verb, ...rest] = args
  switch (verb) {
    case 'list':
    case 'path':
    case 'dump':
      return yes
    case 'clear':
    case 'uninstall':
    case 'enable':
    case 'disable-user':
    case 'suspend':
    case 'unsuspend':
      return oneApp(rest, { none: new Set(['-k']), one: new Set(['--user']) }, isTest, notTest)
    case 'grant':
    case 'revoke':
      return oneApp(rest, USER, isTest, notTest, (w) => w.length === 1)
    case 'reset-permissions':
      return no('reset-permissions resets every app; use pm revoke.')
    default:
      return no(`pm ${verb ?? ''} isn't allowed. Use list, path, dump, clear, uninstall, grant, revoke, enable, disable-user, suspend or unsuspend.`)
  }
}

function checkAm(args: readonly string[], isTest: Is, notTest: Not): Verdict {
  const [verb, ...rest] = args
  switch (verb) {
    case 'force-stop':
    case 'kill':
    case 'clear-debug-app':
      return oneApp(rest, USER, isTest, notTest)
    case 'set-inactive':
      return oneApp(rest, USER, isTest, notTest, (w) => w.length === 0 || (w.length === 1 && (w[0] === 'true' || w[0] === 'false')))
    case 'set-debug-app':
      return oneApp(rest, { none: new Set(['-w', '--persistent']) }, isTest, notTest)
    case 'instrument':
      return oneApp(rest, { none: new Set(['-r', '-w', '--no-window-animation', '--no-hidden-api-checks', '--no-isolated-storage']), one: new Set(['--user']), two: new Set(['-e']) }, isTest, notTest)
    case 'start':
    case 'start-activity':
    case 'startservice':
    case 'start-service':
    case 'start-foreground-service':
    case 'broadcast': {
      // Only intents aimed at test apps: every -n pkg/class and -p pkg, and no intent URI that could name another.
      const parsed = parseOptions(rest, INTENT_FLAGS)
      if (!parsed) return no("That am option isn't allowed. Use -n, -p, -a, -d, -t, -c, -f, the extras (-e, --es, --ei, --ez, --el, --ef, --eu), --display, -W and -S.")
      if (parsed.words.length) return no(`am ${verb} takes no intent URI; use -n, -p, -a and -d.`)
      const targets = parsed.values.filter(([flag]) => flag === '-n' || flag === '-p').map(([, value]) => value)
      if (!targets.length) return no(`am ${verb} needs -n package/activity or -p package, naming a test app.`)
      const bad = targets.find((t) => !isTest(t))
      return bad === undefined ? yes : notTest(bad)
    }
    case 'stack':
      // list and info read; move-task and remove act on the person's own tasks.
      return ['list', 'info'].includes(rest[0] ?? '') ? yes : no('am stack list and am stack info are the only stack commands allowed.')
    case 'get-current-user':
      return yes
    default:
      return no(`am ${verb ?? ''} isn't allowed. Use start, force-stop, kill, broadcast, instrument or set-debug-app.`)
  }
}

/** One shell line from [argv], each word in single quotes so nothing in it is read by the shell. */
export function shellLine(argv: readonly string[]): string {
  return argv.map((a) => `'${a.replaceAll("'", `'\\''`)}'`).join(' ')
}

export const isPackage = (name: string) => PACKAGE.test(name)
