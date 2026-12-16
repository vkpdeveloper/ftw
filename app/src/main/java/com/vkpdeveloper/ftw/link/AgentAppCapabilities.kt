package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.AgentAppRecipes.Launch
import com.vkpdeveloper.ftw.link.AgentAppRecipes.Param

/**
 * The App Actions an app declares in its shortcuts.xml (`<capability>`
 * entries, made for Google Assistant), read for [AgentAppActions] and kept
 * free of Android so they can be tested. Many apps stopped keeping these up
 * to date, so they are offered as unverified until one has worked here.
 *
 * Only capabilities that show or open something are offered: names that
 * start with `actions.intent.GET_` and `actions.intent.OPEN_APP_FEATURE`.
 * Ones that send, call, pay, order or book are left out, as are an app's
 * own custom ones, whose effect can't be known. Every intent goes to the
 * app itself.
 */
internal object AgentAppCapabilities {
    const val ID_PREFIX = "c."
    private const val MAX_CAPABILITIES = 20
    private const val MAX_CHOICES = 30
    private val SCHEMES_REFUSED = setOf("file", "content", "intent", "javascript", "data", "android-app")
    private val NAME = Regex("actions\\.intent\\.[A-Z_]{2,60}")

    /** An element of the XML: its name, attributes (by local name, values resolved) and children. */
    data class Tag(val name: String, val attrs: Map<String, String> = emptyMap(), val children: List<Tag> = emptyList())

    /** One way a capability is started: an intent to [pkg], by url template or by extras. [keys] maps a param's name to its key. */
    data class Target(val action: String, val pkg: String, val cls: String?, val template: String?, val keys: Map<String, String>, val required: Set<String>)

    data class Capability(val name: String, val label: String, val params: List<Param>, val targets: List<Target>) {
        val id: String get() = ID_PREFIX + name
    }

    private val LABELS = mapOf(
        "actions.intent.GET_THING" to "Search in the app",
        "actions.intent.OPEN_APP_FEATURE" to "Open a part of the app by its name",
        "actions.intent.GET_ORDER" to "Show an order",
        "actions.intent.GET_NEWS_ARTICLE" to "Show news",
        "actions.intent.GET_EXERCISE_OBSERVATION" to "Show exercise stats",
        "actions.intent.GET_HEALTH_OBSERVATION" to "Show health stats",
        "actions.intent.GET_REVIEW" to "Show reviews",
        "actions.intent.GET_OFFER" to "Show offers",
        "actions.intent.GET_RESERVATION" to "Show a reservation",
        "actions.intent.GET_CALL_HISTORY" to "Show call history",
        "actions.intent.GET_MESSAGE" to "Show messages",
    )

    fun allowed(name: String): Boolean = NAME.matches(name) && (name.startsWith("actions.intent.GET_") || name == "actions.intent.OPEN_APP_FEATURE")

    /**
     * The capabilities [root] (a `<shortcuts>` element) declares that agents
     * may use, for the app [pkg]. Values that `<shortcut>`s bind to a
     * capability's parameter (OPEN_APP_FEATURE's features) are listed as its
     * choices.
     */
    fun parse(root: Tag, pkg: String): List<Capability> {
        if (root.name != "shortcuts") return emptyList()
        val choices = HashMap<String, LinkedHashSet<String>>()
        for (shortcut in root.children.filter { it.name == "shortcut" }) {
            for (binding in shortcut.children.filter { it.name == "capability-binding" }) {
                val cap = binding.attrs["key"] ?: continue
                for (p in binding.children.filter { it.name == "parameter-binding" }) {
                    val key = p.attrs["key"] ?: continue
                    val value = p.attrs["value"]?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("@") } ?: continue
                    choices.getOrPut("$cap|$key") { LinkedHashSet() }.add(AgentRules.cap(value, 60))
                }
            }
        }
        val out = LinkedHashMap<String, Capability>()
        for (cap in root.children.filter { it.name == "capability" }) {
            val name = cap.attrs["name"]?.trim() ?: continue
            if (!allowed(name) || name in out) continue
            val params = LinkedHashMap<String, Param>()
            val targets = ArrayList<Target>()
            for (intent in cap.children.filter { it.name == "intent" }) {
                val target = target(intent, pkg) ?: continue
                for (p in intent.children.filter { it.name == "parameter" }) {
                    val pName = p.attrs["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    if (pName in params) continue
                    val key = p.attrs["key"] ?: pName
                    val given = choices["$name|$pName"].orEmpty() + choices["$name|$key"].orEmpty()
                    val about = if (given.isEmpty()) words(pName) else "One of: " + given.take(MAX_CHOICES).joinToString(", ")
                    params[pName] = Param(pName, about, required = p.attrs["required"] == "true", max = 300)
                }
                targets += target
            }
            if (targets.isEmpty()) continue
            // A param is required only where every way to start it needs it.
            val needed = targets.map { it.required }.reduce { a, b -> a intersect b }
            val list = params.values.map { it.copy(required = it.name in needed) }
            out[name] = Capability(name, LABELS[name] ?: words(name.removePrefix("actions.intent.")), list, targets)
            if (out.size >= MAX_CAPABILITIES) break
        }
        return out.values.toList()
    }

    private fun target(intent: Tag, pkg: String): Target? {
        val targetPkg = intent.attrs["targetPackage"]?.trim()?.takeIf { it.isNotEmpty() } ?: pkg
        // An app's capability starts the app itself, never another one.
        if (targetPkg != pkg) return null
        val cls = intent.attrs["targetClass"]?.trim()?.takeIf { it.isNotEmpty() }
        if (cls != null && !cls.startsWith(".") && cls.contains('.').not()) return null
        val template = intent.children.firstOrNull { it.name == "url-template" }?.attrs?.get("value")?.trim()?.takeIf { it.isNotEmpty() }
        if (template != null && scheme(template).let { it == null || it in SCHEMES_REFUSED }) return null
        val action = intent.attrs["action"]?.trim()?.takeIf { it.isNotEmpty() } ?: AgentAppRecipes.VIEW
        if (template == null && cls == null) return null
        val keys = LinkedHashMap<String, String>()
        val required = HashSet<String>()
        for (p in intent.children.filter { it.name == "parameter" }) {
            val name = p.attrs["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            keys[name] = p.attrs["key"]?.trim()?.takeIf { it.isNotEmpty() } ?: name
            if (p.attrs["required"] == "true") required += name
        }
        return Target(action, targetPkg, cls?.let { if (it.startsWith(".")) pkg + it else it }, template, keys, required)
    }

    private fun scheme(url: String): String? {
        val colon = url.indexOf(':')
        if (colon <= 0) return null
        val s = url.substring(0, colon).lowercase()
        return s.takeIf { it.all { c -> c.isLetterOrDigit() || c == '+' || c == '-' || c == '.' } }
    }

    /** "thing.name" as "thing name", "GET_ORDER" as "Get order". */
    private fun words(name: String): String {
        val plain = name.replace('_', ' ').replace('.', ' ').lowercase().trim()
        return plain.replaceFirstChar { it.uppercase() }
    }

    /**
     * What starts [cap] with [values] (by param name, already checked): the
     * first way whose required params are all given. Fails when none is.
     */
    fun launch(cap: Capability, values: Map<String, String>): Launch {
        val target = cap.targets.firstOrNull { t -> t.required.all { it in values } }
            ?: throw LinkError.failed("Give ${cap.targets.first().required.first { it !in values }}")
        val byKey = values.mapNotNull { (name, value) -> target.keys[name]?.let { it to value } }.toMap()
        if (target.template != null) {
            val url = fill(target.template, byKey)
            if (scheme(url).let { it == null || it in SCHEMES_REFUSED }) throw LinkError.failed("That app's action makes a link it can't open")
            return Launch(target.action, url, target.pkg, cls = target.cls)
        }
        return Launch(target.action, pkg = target.pkg, cls = target.cls, extras = byKey)
    }

    private val EXPRESSION = Regex("\\{([?&+#]?)([A-Za-z0-9_.,%-]+)\\}")

    /**
     * [template] (RFC 6570, the forms App Actions use) with [values] by key:
     * {k} and {+k} the value, {?a,b} and {&a,b} query parts for the values
     * given, {#k} a fragment. A key with no value leaves nothing.
     */
    fun fill(template: String, values: Map<String, String>): String = EXPRESSION.replace(template) { m ->
        val op = m.groupValues[1]
        val keys = m.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        when (op) {
            "?", "&" -> {
                val parts = keys.mapNotNull { k -> values[k]?.let { "$k=${AgentAppRecipes.enc(it)}" } }
                if (parts.isEmpty()) "" else op + parts.joinToString("&")
            }
            "#" -> keys.mapNotNull { values[it] }.joinToString(",") { AgentAppRecipes.enc(it) }.let { if (it.isEmpty()) "" else "#$it" }
            else -> keys.mapNotNull { values[it] }.joinToString(",") { AgentAppRecipes.enc(it) }
        }
    }
}
