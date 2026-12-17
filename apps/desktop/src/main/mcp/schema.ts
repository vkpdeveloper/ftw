// The small part of JSON Schema the tools use, and a lenient check of a tool's arguments against it.

export interface ScalarSchema {
  type: 'string' | 'integer' | 'number' | 'boolean'
  description?: string
  enum?: readonly string[]
  minimum?: number
  maximum?: number
  minLength?: number
  maxLength?: number
  default?: string | number | boolean
}

/** A list of objects, plain values or lists (a path's [x, y] points), each checked against [items]; with additionalProperties, a property it doesn't name is kept for the caller to check. */
export interface ArraySchema {
  type: 'array'
  description?: string
  items: ObjectSchema | ScalarSchema | ArraySchema
  minItems?: number
  maxItems?: number
}

/** An object of names to text (an app action's params): numbers and true or false are taken as text. */
export interface MapSchema {
  type: 'object'
  description?: string
  additionalProperties: { type: 'string'; maxLength?: number }
  maxProperties?: number
}

export type PropSchema = ScalarSchema | ArraySchema | MapSchema

export interface ObjectSchema {
  type: 'object'
  properties: Record<string, PropSchema>
  required?: readonly string[]
  additionalProperties: boolean
}

export type Checked = { ok: true; args: Record<string, unknown> } | { ok: false; error: string }

/**
 * The arguments, checked and lightly mended: a number or a true/false sent as
 * text becomes one, and null counts as left out, as some clients send them so.
 * The error says what to send instead.
 */
export function checkArgs(schema: ObjectSchema, raw: unknown): Checked {
  if (raw === undefined || raw === null) raw = {}
  if (typeof raw !== 'object' || Array.isArray(raw)) return { ok: false, error: 'Arguments must be an object.' }
  const args: Record<string, unknown> = {}
  const names = Object.keys(schema.properties)
  for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
    const prop = Object.hasOwn(schema.properties, key) ? schema.properties[key] : undefined
    if (!prop && schema.additionalProperties) {
      if (value !== null && value !== undefined) args[key] = value
      continue
    }
    if (!prop) return { ok: false, error: names.length ? `Unknown argument "${key}". This tool takes: ${names.join(', ')}.` : `Unknown argument "${key}". This tool takes no arguments.` }
    if (value === null || value === undefined) continue
    if (prop.type === 'array') {
      const list = checkList(prop, value)
      if (!list.ok) return { ok: false, error: `"${key}" ${list.error}` }
      args[key] = list.items
      continue
    }
    if (prop.type === 'object') {
      const map = checkMap(prop, value)
      if (!map.ok) return { ok: false, error: `"${key}" ${map.error}` }
      args[key] = map.values
      continue
    }
    const mended = mend(prop, value)
    const problem = mended === undefined ? `should be ${typeWords(prop)}` : problemWith(prop, mended)
    if (problem) return { ok: false, error: `"${key}" ${problem}.` }
    args[key] = mended
  }
  for (const key of schema.required ?? []) {
    if (args[key] === undefined) return { ok: false, error: `"${key}" is required: ${schema.properties[key]?.description ?? ''}`.trim() }
  }
  return { ok: true, args }
}

/** A list and each of its objects; a list sent as JSON text is read too. */
function checkList(prop: ArraySchema, raw: unknown): { ok: true; items: unknown[] } | { ok: false; error: string } {
  let value = raw
  if (typeof value === 'string') {
    try {
      value = JSON.parse(value)
    } catch {}
  }
  if (!Array.isArray(value)) return { ok: false, error: 'should be a list.' }
  if (prop.minItems !== undefined && value.length < prop.minItems) return { ok: false, error: `should hold at least ${prop.minItems}.` }
  if (prop.maxItems !== undefined && value.length > prop.maxItems) return { ok: false, error: `should hold at most ${prop.maxItems}.` }
  const items: unknown[] = []
  const itemSchema = prop.items
  for (const [k, item] of value.entries()) {
    if (itemSchema.type === 'array') {
      const inner = checkList(itemSchema, item)
      if (!inner.ok) return { ok: false, error: `item ${k + 1} ${inner.error}` }
      items.push(inner.items)
      continue
    }
    if (itemSchema.type !== 'object') {
      const mended = item === null || item === undefined ? undefined : mend(itemSchema, item)
      const problem = mended === undefined ? `should be ${typeWords(itemSchema)}` : problemWith(itemSchema, mended)
      if (problem) return { ok: false, error: `item ${k + 1} ${problem}.` }
      items.push(mended)
      continue
    }
    const checked = checkArgs(itemSchema, item)
    if (!checked.ok || item === null || item === undefined) return { ok: false, error: `item ${k + 1}: ${checked.ok ? 'should be an object.' : checked.error}` }
    items.push(checked.args)
  }
  return { ok: true, items }
}

/** An object of names to text; one sent as JSON text is read too. */
function checkMap(prop: MapSchema, raw: unknown): { ok: true; values: Record<string, string> } | { ok: false; error: string } {
  let value = raw
  if (typeof value === 'string') {
    try {
      value = JSON.parse(value)
    } catch {}
  }
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return { ok: false, error: 'should be an object of names to values, such as {"to": "Home"}.' }
  const entries = Object.entries(value as Record<string, unknown>).filter(([, v]) => v !== null && v !== undefined)
  if (prop.maxProperties !== undefined && entries.length > prop.maxProperties) return { ok: false, error: `should hold at most ${prop.maxProperties} values.` }
  const values: Record<string, string> = {}
  const most = prop.additionalProperties.maxLength
  for (const [name, v] of entries) {
    if (typeof v !== 'string' && typeof v !== 'number' && typeof v !== 'boolean') return { ok: false, error: `"${name}" should be text.` }
    const text = String(v)
    if (most !== undefined && text.length > most) return { ok: false, error: `"${name}" should be at most ${most} characters.` }
    values[name] = text
  }
  return { ok: true, values }
}

function typeWords(prop: ScalarSchema): string {
  if (prop.enum) return `one of ${prop.enum.map((v) => JSON.stringify(v)).join(', ')}`
  return prop.type === 'integer' ? 'a whole number' : prop.type === 'number' ? 'a number' : prop.type === 'boolean' ? 'true or false' : 'text'
}

function mend(prop: ScalarSchema, value: unknown): unknown {
  switch (prop.type) {
    case 'string':
      return typeof value === 'string' ? value : typeof value === 'number' && !prop.enum ? String(value) : undefined
    case 'boolean':
      if (typeof value === 'boolean') return value
      if (value === 'true') return true
      if (value === 'false') return false
      return undefined
    case 'integer':
    case 'number': {
      const n = typeof value === 'number' ? value : typeof value === 'string' && value.trim() !== '' ? Number(value) : NaN
      if (!Number.isFinite(n)) return undefined
      if (prop.type === 'integer' && !Number.isInteger(n)) return undefined
      return n
    }
  }
}

function problemWith(prop: ScalarSchema, value: unknown): string | null {
  if (prop.enum && !prop.enum.includes(value as string)) return `should be ${typeWords(prop)}`
  if (typeof value === 'number') {
    if (prop.minimum !== undefined && value < prop.minimum) return `should be at least ${prop.minimum}`
    if (prop.maximum !== undefined && value > prop.maximum) return `should be at most ${prop.maximum}`
  }
  if (typeof value === 'string') {
    if (prop.minLength !== undefined && value.length < prop.minLength) return prop.minLength === 1 ? 'should not be empty' : `should be at least ${prop.minLength} characters`
    if (prop.maxLength !== undefined && value.length > prop.maxLength) return `should be at most ${prop.maxLength} characters`
  }
  return null
}
