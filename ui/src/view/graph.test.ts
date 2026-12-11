import { describe, it, expect } from 'vitest';
import { buildVisibleGraph } from './graph';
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
 it('starts collapsed, reuses shared service and shows the additional caller',()=>{
  const result=project();
  expect(result.nodes).toHaveLength(4);
  expect(result.nodes.every(n=>!n.data.expanded && n.data.methods.length===0)).toBe(true);
  expect(result.nodes.filter(n=>n.id==='Service')).toHaveLength(1);
  expect(result.edges.some(e=>e.source==='Job'&&e.target==='Service')).toBe(true);
  expect(result.edges.some(e=>e.source===e.target)).toBe(false);
 });
 it('connects the exact call row to the exact repository method',()=>{
  const result=project(['Service','Repository'],['createOrder']);
  const edge=result.edges.find(e=>e.target==='Repository')!;
  expect(edge.sourceHandle).toBe('call:save-row');
  expect(edge.targetHandle).toBe('method:save');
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
