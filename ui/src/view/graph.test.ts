import { describe, it, expect } from 'vitest';
import { buildVisibleGraph } from './graph';
import { callRows, filterNoise } from './calls';
import type { ProjectGraph, GraphClass, GraphMethod, CallSite } from '../types';
const method = (id: string, calls: CallSite[] = []): GraphMethod => ({id, name:id, signature:id+'()',file:'Demo.java',line:1,publicMethod:true,testSource:false,calls});
const call = (id: string, target: string, cls: string): CallSite => ({id,label:target+'()',kind:'CALL',order:0,line:12,external:false,targetMethodId:target,targetClassId:cls});
const cls = (id: string, methods: GraphMethod[], entry=false): GraphClass => ({id,name:id,qualifiedName:id,kind:'Class',file:'Demo.java',line:1,entry,testSource:false,entryMethodIds:entry?[methods[0].id]:[],methods});
const graph: ProjectGraph = {projectName:'test',projectPath:'',javaFiles:4,analyzedMethods:5,entryClassIds:['Controller'],diagnostics:[],classes:[
 cls('Controller',[method('entry',[call('create','createOrder','Service')])],true),
 cls('Service',[method('createOrder',[call('validate','validate','Service'),call('save-row','save','Repository')]),method('validate')]),
 cls('Repository',[method('save')]),
 cls('Job',[method('batch',[call('shared','createOrder','Service')])]),
]};
const project = (expanded: string[]=[], open: string[]=[]) => buildVisibleGraph(graph,'all',new Set(expanded),new Set(open),()=>{},()=>{},()=>{});
describe('hierarchical source projection',()=>{
 it('bounds many roots and additional callers before laying out a large project',()=>{
  const classes = Array.from({length:2000},(_,i)=>cls('C'+i,[method('m'+i,[call('to-service'+i,'shared','Shared')])],true));
  classes.push(cls('Shared',[method('shared')]));
  const big: ProjectGraph = {...graph,classes,entryClassIds:classes.slice(0,-1).map(c=>c.id)};
  const started=performance.now();
  const result=buildVisibleGraph(big,'all',new Set(),new Set(),()=>{},()=>{},()=>{});
  expect(result.nodes.length).toBeLessThanOrEqual(120);
  expect(result.edges.length).toBeLessThanOrEqual(240);
  expect(result.overflow).toBe(1);
  expect(performance.now()-started).toBeLessThan(5000);
 });
 it('bounds dense connections even when every class is already reachable',()=>{
  const classes=Array.from({length:45},(_,i)=>cls('D'+i,[method('d'+i,
    Array.from({length:45},(_,j)=>call('dense'+i+'-'+j,'d'+j,'D'+j)))],true));
  const big: ProjectGraph={...graph,classes,entryClassIds:classes.map(c=>c.id)};
  const result=buildVisibleGraph(big,'all',new Set(),new Set(),()=>{},()=>{},()=>{});
  expect(result.edges.length).toBeLessThanOrEqual(240);
  expect(result.overflow).toBe(1);
 });
 it('starts collapsed, reuses shared service and shows the additional caller',()=>{
  const result=project();
  expect(result.nodes).toHaveLength(4);
  expect(result.nodes.every(n=>!n.data.expanded && n.data.methods.length===0)).toBe(true);
  expect(result.nodes.filter(n=>n.id==='Service')).toHaveLength(1);
  expect(result.edges.some(e=>e.source==='Job'&&e.target==='Service')).toBe(true);
  expect(result.edges.some(e=>e.source===e.target)).toBe(false);
 });
 it('does not draw internal class-call edges',()=>{
  const result=project(['Service'],['createOrder']);
  expect(result.edges.some(edge=>edge.source==='Service'&&edge.target==='Service')).toBe(false);
  const service=result.nodes.find(node=>node.id==='Service')!;
  expect(service.data.methods.find(item=>item.id==='createOrder')!.calls[0].targetClassId).toBe('Service');
 });
 it('focuses one method, its downstream flow and direct callers only',()=>{
  const unrelated=cls('Unrelated',[method('unrelated',[call('unrelated-call','save','Repository')])],true);
  const focused=buildVisibleGraph({...graph,classes:[...graph.classes,unrelated]},'all',new Set(['Service','Repository']),new Set(['createOrder']),()=>{},()=>{},()=>{},
    {focus:{kind:'method',id:'createOrder'}});
  expect(focused.nodes.map(node=>node.id).sort()).toEqual(['Controller','Job','Repository','Service']);
  expect(focused.edges.some(edge=>edge.source==='Controller'&&edge.target==='Service')).toBe(true);
  expect(focused.edges.some(edge=>edge.source==='Job'&&edge.target==='Service')).toBe(true);
  expect(focused.nodes.some(node=>node.id==='Unrelated')).toBe(false);
 });
 it('places explicit paired markers around nested loop call groups',()=>{
  const outer={id:'outer',kind:'for' as const,header:'for (int i = 0; i < 3; i++)',startOffset:20,line:4,endLine:12};
  const inner={id:'inner',kind:'while' as const,header:'while (running)',startOffset:40,line:6,endLine:8};
  const rows=callRows([
   {...call('before','x','Other'),order:0},
   {...call('inside','x','Other'),order:1,loops:[outer,inner]},
   {...call('after','x','Other'),order:2},
  ]);
  expect(rows.map(row=>row.kind==='call' ? `call:${row.call.id}` : `${row.kind}:${row.context.context.id}`)).toEqual([
   'call:before','start:outer','start:inner','call:inside','end:inner','end:outer','call:after',
  ]);
 });
 it('nests calls in if/else blocks and closes each branch before the next call',()=>{
  const thenBlock={id:'then',kind:'if' as const,header:'if (valid())',startOffset:10,line:2,endLine:4};
  const elseBlock={id:'else',kind:'else' as const,header:'else',startOffset:10,line:5,endLine:7};
  const rows=callRows([
   {...call('before','x','Other'),order:0},
   {...call('then','x','Other'),order:1,branches:[thenBlock]},
   {...call('else','x','Other'),order:2,branches:[elseBlock]},
   {...call('after','x','Other'),order:3},
  ]);
  expect(rows.map(row=>row.kind==='call'?`call:${row.call.id}`:`${row.kind}:${row.context.context.id}`)).toEqual([
   'call:before','start:then','call:then','end:then','start:else','call:else','end:else','call:after',
  ]);
 });
 it('filters known noise without changing the complete raw graph',()=>{
  const raw=structuredClone(graph);
  raw.classes[1].methods[0].calls[0].noiseReason='日志调用';
  raw.classes[1].methods[1].noiseReason='字段 getter';
  const visible=filterNoise(raw,true);
  expect(visible.classes[1].methods.map(item=>item.id)).toEqual(['createOrder']);
  expect(visible.classes[1].methods[0].calls).toHaveLength(1);
  expect(filterNoise(raw,false)).toEqual(raw);
  expect(raw.classes[1].methods).toHaveLength(2);
 });
 it('removes data/entity classes and empty fallback entry roots',()=>{
  const data=cls('History',[method('set-enterprise-id')],true); data.kind='Data';
  data.methods[0].noiseReason='字段 setter';
  const entity=cls('OrderEntity',[method('get-id')],true); entity.kind='Entity';
  entity.methods[0].noiseReason='字段 getter';
  const caller=cls('HistoryService',[method('build',[call('new-history','set-enterprise-id','History'),call('entity-read','get-id','OrderEntity')])],true);
  const raw:ProjectGraph={...graph,entryClassIds:['Controller','History','OrderEntity','HistoryService'],classes:[...graph.classes,data,entity,caller]};
  const visible=filterNoise(raw,true);
  expect(visible.classes.map(item=>item.id)).not.toContain('History');
  expect(visible.classes.map(item=>item.id)).not.toContain('OrderEntity');
  expect(visible.entryClassIds).not.toContain('History');
  expect(visible.entryClassIds).not.toContain('OrderEntity');
  expect(visible.classes.find(item=>item.id==='HistoryService')!.methods[0].calls).toHaveLength(0);
  const focused=buildVisibleGraph(visible,'all',new Set(),new Set(),()=>{},()=>{},()=>{},
    {focus:{kind:'method',id:'createOrder'}});
  expect(focused.nodes.map(node=>node.id)).not.toContain('History');
  expect(focused.nodes.map(node=>node.id)).not.toContain('OrderEntity');
 });
 it('connects the exact call row to the exact repository method',()=>{
  const result=project(['Service','Repository'],['createOrder']);
  const edge=result.edges.find(e=>e.target==='Repository')!;
  expect(edge.sourceHandle).toBe('call:save-row');
  expect(edge.targetHandle).toBe('method:save');
  expect(edge.label).toBeUndefined();
  expect(edge.interactionWidth).toBe(24);
  expect(result.nodes.find(n=>n.id==='Repository')!.data.methods[0].calls).toHaveLength(0);
 });
 it('reveals other outbound calls when opening a shared caller method',()=>{
  graph.classes.push(cls('Audit',[method('audit')]));
  graph.classes[3].methods[0].calls.push(call('audit-row','audit','Audit'));
  const closed=project();
  expect(closed.nodes.some(n=>n.id==='Audit')).toBe(false);
  const opened=project(['Job','Audit'],['batch']);
  expect(opened.edges.some(e=>e.source==='Job'&&e.target==='Audit'&&e.sourceHandle==='call:audit-row')).toBe(true);
  graph.classes.pop();
  graph.classes[3].methods[0].calls.pop();
 });
 it('returns aggregate class edges after collapsing and terminates recursive graphs',()=>{
  graph.classes[1].methods[1].calls=[call('recurse','createOrder','Service')];
  const result=project();
  expect(result.nodes).toHaveLength(4);
  expect(result.edges.find(e=>e.target==='Repository')!.sourceHandle).toBe('class:Service');
  expect(result.overflow).toBe(0);
 });
});
