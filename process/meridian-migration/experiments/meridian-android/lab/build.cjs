const fs=require('node:fs'),react=require('react'),{renderToStaticMarkup}=require('react-dom/server'),lucide=require('lucide-react')
const names='Compass Search Wifi WifiOff Signal BatteryFull Layers3 Scan Moon Sun MapPin Route ArrowRight ArrowUpRight ArrowLeft ArrowUp Check CheckCircle2 Plus Minus Undo2 Redo2 ChevronsUpDown ChevronDown ChevronUp ChevronRight MoreHorizontal MoreVertical Share2 MapPinned Map Download ArrowDownToLine PackageOpen GripVertical Spline MousePointerClick Milestone Navigation Bookmark FolderOpen Mountain Bike Flag Target CircleDot Shuffle Pin House X Smartphone Send Monitor SmartphoneNfc SlidersHorizontal Shirt Trash2 RotateCcw Waypoints RotateCw ShieldCheck Save Info Copy FileOutput FileCode FileText HardDrive Link2 RefreshCcw PencilLine CloudOff Clock3 History Activity CircleArrowUp CircleArrowDown Radio CornerUpLeft ArrowUpDown CloudDownload Cable FileArchive BadgeCheck LocateFixed Eye EyeOff RouteOff Move MoveVertical MapPinPlus MoveUpRight Laptop MapIcon LoaderCircle Settings2 PenTool SquareArrowOutUpRight PlusCircle CirclePlus Ellipsis List PlusCircle CircleHelp SlidersVertical PanelBottomOpen CircleChevronDown Bluetooth'.split(' ')
const svg=Array.from(new Set(names)).map(n=>{
 if(!lucide[n]){console.warn('no',n);return ''}
 return '<symbol id="i-'+n+'" viewBox="0 0 24 24">'+renderToStaticMarkup(react.createElement(lucide[n])).replace(/<svg[^>]*>|<\/svg>/g,'')+'</symbol>'
}).join('')
let icon='<svg style="position:absolute;width:0;height:0" aria-hidden="true"><defs>'+svg+'</defs></svg>'
const topo='<svg viewBox="0 0 960 960" fill="none" stroke="currentColor" stroke-width="1">'+Array.from({length:29},(_,i)=>{
let d=''
for(let n=0;n<=240;n++){
 const a=n*Math.PI/120,r=100+i*17+27*Math.sin(a*3+.4+i/22)+14*Math.cos(a*5+i/12)+29*Math.cos(2*a-.3)+Math.sin(a*11)*3
 d+=(n?'L':'M')+(485+r*Math.cos(a)).toFixed(1)+' '+(494+r*Math.sin(a)).toFixed(1)
}
return '<path d="'+d+'Z"/>'
}).join('')+'</svg>'
const file=s=>fs.readFileSync(s,'utf8')
let raw=file('lab/frame.html')
const items={ICONS:icon,TOPO:topo,DATA:file('lab/data.json'),CSS:file('lab/design.css'),JS:file('lab/ui.js')}
for(const [name,rep] of Object.entries(items))raw=raw.replace('__'+name+'__',()=>rep)
raw=raw.replace('</body>','<!-- '+file('../../node_modules/lucide-react/LICENSE').replaceAll('--','- ')+' -->\n</body>')
fs.writeFileSync('Meridian-Android.html',raw)
console.log('Built',raw.length)
