// Tokens an agent reads for a screen today, and with a compact layout: a tappable row and its plain text children on one line, no @x,y on numbered elements, TextView left out.
//   bun bench/compact-screen.ts
import { parseScreen, renderScreen, type ScreenNode } from '../src/main/mcp/screen'
type Node = Record<string, unknown>
function chat(): Node[] { const n: Node[] = [{ i: 0, cls: 'FrameLayout', b: [0,0,1080,2400], depth: 0 }]; const add=(x:Node)=>n.push({i:n.length,...x})
 add({cls:'ImageButton',desc:'Navigate up',b:[0,90,120,210],click:true,depth:2,parent:0}); add({cls:'TextView',text:'Mom',id:'conversation_contact_name',b:[140,100,600,160],click:true,depth:2,parent:0})
 add({cls:'RecyclerView',b:[0,220,1080,2140],scroll:true,depth:2,parent:0}); for(let k=0;k<14;k++) add({cls:'TextView',text:`Message number ${k} with a few words in it`,id:'message_text',b:[40,260+k*130,700,360+k*130],long:true,depth:4,parent:3})
 add({cls:'EditText',hint:'Message',id:'entry',b:[120,2160,860,2300],edit:true,click:true,focus:true,depth:2,parent:0}); add({cls:'ImageButton',desc:'Send',id:'send',b:[880,2160,1060,2300],click:true,depth:2,parent:0}); return n }
function list(rows:number, mark:(k:number, part:'row'|'title'|'summary')=>Node=()=>({})):Node[]{ const n:Node[]=[{i:0,cls:'FrameLayout',b:[0,0,1080,2400],depth:0},{i:1,cls:'RecyclerView',b:[0,220,1080,2400],scroll:true,depth:2,parent:0}]
 for(let k=0;k<rows;k++){const row=n.length; n.push({i:row,cls:'LinearLayout',b:[0,220+k*72,1080,292+k*72],click:true,depth:3,parent:1,...mark(k,'row')}); n.push({i:row+1,cls:'TextView',text:`Row title ${k+1}`,b:[40,225+k*72,800,260+k*72],depth:4,parent:row,...mark(k,'title')}); n.push({i:row+2,cls:'TextView',text:'A short line about what it does',b:[40,260+k*72,800,290+k*72],depth:4,parent:row,...mark(k,'summary')}); n.push({i:row+3,cls:'Switch',b:[900,230+k*72,1040,282+k*72],check:true,checked:k%3===0,click:true,depth:4,parent:row})} return n }
const q=(s:string)=>JSON.stringify(s)
function compact(nodes: ScreenNode[]): string {
  const kids = new Map<number, ScreenNode[]>(); for (const n of nodes) if (n.parent!==undefined){ (kids.get(n.parent) ?? kids.set(n.parent,[]).get(n.parent)!).push(n) }
  const merged = new Set<number>(); const out: string[] = []
  for (const n of nodes) {
    if (merged.has(n.i)) continue
    const ch = kids.get(n.i) ?? []
    let words: string[] = []
    if (n.click && ch.length) { for (const c of ch) if (!c.click && !c.edit && !c.scroll && (c.text||c.desc) && !(kids.get(c.i)?.length)) { words.push(q(c.text ?? c.desc!)); merged.add(c.i) } }
    const parts = [`[${n.i}]`]
    if (!(n.cls==='TextView' || (words.length && /Layout|View$/.test(n.cls)))) parts.push(n.cls)
    if (n.text) parts.push(q(n.text)); if (n.desc && n.desc!==n.text) parts.push(`desc=${q(n.desc)}`); if (n.hint) parts.push(`hint=${q(n.hint)}`)
    if (words.length) parts.push(words.join(' · '))
    if (n.scroll) parts.push(`box=${n.b.join(',')}`)
    const f:string[]=[]; if(n.click)f.push('click'); if(n.long)f.push('long'); if(n.edit)f.push('edit'); if(n.scroll)f.push('scroll'); if(n.check||n.checked!==undefined)f.push(n.checked?'on':'off'); if(n.focus)f.push('focused')
    parts.push(...f)
    if (!n.text && !n.desc && !n.hint && !words.length && !n.click && !n.scroll && !n.edit) continue
    out.push('  '.repeat(Math.min(n.depth>>1,6))+parts.join(' '))
  }
  return out.join('\n')
}
// Rows with a disabled or focused part: a whole row disabled (as Android's settings do), one title focused, every fifth summary alone disabled.
const disabledRows = list(30, (k) => (k % 5 === 0 ? { dis: true } : {}))
const focusedTitle = list(30, (k, part) => (k === 4 && part === 'title' ? { focus: true } : {}))
const disabledSummaries = list(30, (k, part) => (k % 5 === 0 && part === 'summary' ? { dis: true } : {}))
for (const [name, nodes] of [['chat',chat()],['list30',list(30)],['list80',list(80)],['list30, 6 rows disabled',disabledRows],['list30, a title focused',focusedTitle],['list30, 6 summaries alone disabled',disabledSummaries]] as const) {
  const s = parseScreen({ pkg:'com.example', app:'Example', w:1080,h:2400, keyboard:false, nodes, snap:1 })!
  const a = renderScreen(s), b = compact(s.nodes)
  console.log(name, 'today', Math.ceil(a.length/4), 'compact', Math.ceil(b.length/4), Math.round(100-100*b.length/a.length)+'%')
  if (name==='list30') console.log(b.split('\n').slice(0,8).join('\n'))
}
