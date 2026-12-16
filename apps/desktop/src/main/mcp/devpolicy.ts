// Dev Mode's shell commands: which ones an agent may run on the phone, over a cable or the phone's own debugging lane.
// The same rules as the phone's DevShellPolicy.kt, which checks them again for its own lane.

/** A package name, as Android writes one. */
const PACKAGE = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$/

/** Settings an agent may change for a test: animations and text size. */
export const SETTINGS_PUT = new Set(['window_animation_scale', 'transition_animation_scale', 'animator_duration_scale', 'font_scale'])

/** dumpsys services worth reading for a test; others (notifications, accounts) hold the person's own things. */
export const DUMPSYS = new Set(['activity', 'package', 'meminfo', 'gfxinfo', 'window', 'display', 'cpuinfo', 'batterystats', 'procstats', 'jobscheduler', 'alarm', 'battery', 'input'])

const RUN_AS = new Set(['ls', 'cat', 'find', 'du', 'stat'])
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
      return no(`cmd ${service ?? ''} isn't allowed. Use cmd package, cmd activity, cmd appops or cmd uimode night.`)
    }
    case 'dumpsys': {
      const service = rest[0]
      if (!service || !DUMPSYS.has(service)) return no(`dumpsys ${service ?? ''} isn't allowed. These are: ${[...DUMPSYS].join(', ')}.`)
      return yes
    }
    case 'settings': {
      const [verb, table, key] = rest
      if (!['global', 'system', 'secure'].includes(table ?? '')) return no('settings needs global, system or secure.')
      if (verb === 'get' && key && rest.length === 3) return yes
      if (verb === 'put' && key && SETTINGS_PUT.has(key) && rest.length === 4 && /^\d+(\.\d+)?$/.test(rest[3] ?? '')) return yes
      return no(`Only settings get, and settings put for ${[...SETTINGS_PUT].join(', ')}, are allowed.`)
    }
    case 'input':
      return ['tap', 'swipe', 'text', 'keyevent', 'draganddrop', 'roll', 'press'].includes(rest[0] ?? '') ? yes : no('input tap, swipe, text, keyevent, press, roll or draganddrop.')
    case 'wm':
      return rest.length === 1 && ['size', 'density'].includes(rest[0] ?? '') ? yes : no('Only wm size and wm density, to read them.')
    case 'logcat':
      if (!rest.includes('-d')) return no('logcat needs -d, so it prints what is there and stops.')
      return rest.every((a) => LOGCAT_FLAGS.test(a)) ? yes : no('That logcat option isn\'t allowed.')
    case 'run-as': {
      const [pkg, tool] = rest
      if (!isTest(pkg)) return notTest(pkg)
      return tool && RUN_AS.has(tool) ? yes : no(`run-as can run ${[...RUN_AS].join(', ')}.`)
    }
    case 'monkey': {
      const at = rest.indexOf('-p')
      return at >= 0 && isTest(rest[at + 1]) ? yes : notTest(at >= 0 ? rest[at + 1] : undefined)
    }
    default:
      return no(`${cmd} isn't allowed. These are: pm, am, cmd, dumpsys, settings, input, wm, logcat, getprop, pidof, run-as, monkey.`)
  }
}

type Is = (arg: string | undefined) => boolean
type Not = (arg: string | undefined) => Verdict

function checkPm(args: readonly string[], isTest: Is, notTest: Not): Verdict {
  const [verb, ...rest] = args
  const last = rest.filter((a) => !a.startsWith('-')).at(0)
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
      return isTest(last) ? yes : notTest(last)
    case 'grant':
    case 'revoke':
    case 'reset-permissions':
      return verb === 'reset-permissions' ? no('reset-permissions resets every app; use pm revoke.') : isTest(last) ? yes : notTest(last)
    default:
      return no(`pm ${verb ?? ''} isn't allowed. Use list, path, dump, clear, uninstall, grant, revoke, enable, disable-user, suspend or unsuspend.`)
  }
}

function checkAm(args: readonly string[], isTest: Is, notTest: Not): Verdict {
  const [verb, ...rest] = args
  switch (verb) {
    case 'force-stop':
    case 'kill':
    case 'set-inactive':
    case 'clear-debug-app':
      return isTest(rest.filter((a) => !a.startsWith('-')).at(0)) ? yes : notTest(rest.at(-1))
    case 'set-debug-app':
      return isTest(rest.at(-1)) ? yes : notTest(rest.at(-1))
    case 'start':
    case 'start-activity':
    case 'startservice':
    case 'start-service':
    case 'start-foreground-service':
    case 'broadcast': {
      // Only intents aimed at a test app: -n pkg/class or -p pkg.
      const n = rest.indexOf('-n')
      const p = rest.indexOf('-p')
      const target = n >= 0 ? rest[n + 1] : p >= 0 ? rest[p + 1] : undefined
      if (!target) return no(`am ${verb} needs -n package/activity or -p package, naming a test app.`)
      return isTest(target) ? yes : notTest(target)
    }
    case 'instrument':
      return isTest(rest.at(-1)) ? yes : notTest(rest.at(-1))
    case 'stack':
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
