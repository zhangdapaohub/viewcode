import { test, expect } from '@playwright/test';
import fs from 'node:fs';
const graph=JSON.parse(fs.readFileSync('../build/verification/demo-graph.json','utf8'));
test('actual PSI graph supports collapse, shared callers, exact handles, leafs and source navigation',async({page})=>{
 const errors:string[]=[];
 page.on('pageerror', e=>errors.push(e.message));
 const warnings:string[]=[];
 page.on('console',msg=>{if(msg.type()==='warn'||msg.type()==='error')warnings.push(msg.text());});
 await page.addInitScript((g)=>{
  (window as any).sent=[];
  (window as any).viewcodeHostReady=true;
  (window as any).viewcodeSendToHost=(message:any)=>{
   (window as any).sent.push(message);
   if(message.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',projectName:g.projectName}),0);
   if(message.type==='analyze')setTimeout(()=>(window as any).viewcodeReceive({type:'analysis',graph:g}),0);
  };
 },graph);
 await page.goto('/');
 await expect(page.getByRole('button',{name:'开始分析',exact:true})).toBeVisible();
 expect((await page.evaluate(()=>(window as any).sent)).some((m:any)=>m.type==='analyze')).toBe(false);
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('button',{name:'展开 OrderService',exact:true})).toBeVisible();
 await expect(page.locator('.vc-method')).toHaveCount(0);
 await expect(page.locator('.vc-class-title',{hasText:'OrderService'})).toHaveCount(1);
 await expect(page.locator('.vc-class-title',{hasText:'OrderBatchJob'})).toHaveCount(1);
 await page.screenshot({path:'../build/verification/collapsed.png'});
 await page.getByRole('button',{name:'展开 OrderService',exact:true}).click();
 await page.getByRole('button',{name:/展开 createOrder\(/}).click();
 await expect(page.locator('.vc-call-name',{hasText:'orderRepository.save()'})).toBeVisible();
 const service=graph.classes.find((c:any)=>c.name==='OrderService');
 const create=service.methods.find((m:any)=>m.name==='createOrder');
 const save=create.calls.find((c:any)=>c.label==='orderRepository.save()');
 const repository=page.locator('.vc-class').filter({has:page.locator('.vc-class-title',{hasText:'OrderRepository'})});
 await expect(repository.locator('.vc-method-name',{hasText:'save('})).toBeVisible();
 await expect(repository.getByRole('button',{name:/展开 save\(/})).toHaveCount(0);
 await expect(page.locator(`[data-handleid="call:${save.id}"]`)).toHaveCount(1);
 await expect(page.locator(`[data-handleid="method:${save.targetMethodId}"]`)).toHaveCount(2);
 await expect.poll(()=>page.locator('.react-flow__edge-path').count()).toBeGreaterThan(3);
 await page.getByRole('button',{name:'切换主题'}).click();
 await expect(page.locator('.vc-app')).toHaveClass(/theme-light/);
 await page.getByRole('button',{name:'切换主题'}).click();
 await page.screenshot({path:'../build/verification/expanded.png'});
 await page.locator('.vc-call-name',{hasText:'orderRepository.save()'}).click();
 const sent=await page.evaluate(()=>(window as any).sent);
 expect(sent.some((m:any)=>m.type==='openSource'&&m.line===save.line)).toBe(true);
 await page.getByRole('button',{name:'全部收起'}).click();
 await expect(page.locator('.vc-method')).toHaveCount(0);
 expect(errors).toEqual([]);
 expect(warnings.filter(w=>w.includes('Couldn\'t create edge'))).toEqual([]);
});

test('manual scan reports progress, can cancel and starts with a single entry',async({page})=>{
 await page.addInitScript((g)=>{
  const roots=JSON.parse(JSON.stringify(g));
  const job=roots.classes.find((c:any)=>c.name==='OrderBatchJob');
  job.entry=true;job.entryMethodIds=job.methods.filter((m:any)=>m.publicMethod).map((m:any)=>m.id);
  roots.entryClassIds.push(job.id);
  (window as any).sent=[];(window as any).scanCount=0;(window as any).viewcodeHostReady=true;
  (window as any).viewcodeSendToHost=(m:any)=>{
   (window as any).sent.push(m);
   if(m.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',projectName:'Large project'}),0);
   if(m.type==='analyze'){
    (window as any).scanCount++;
    if((window as any).scanCount===1)setTimeout(()=>(window as any).viewcodeReceive({type:'progress',message:'读取类与方法 20/2000'}),0);
    else setTimeout(()=>(window as any).viewcodeReceive({type:'analysis',graph:roots}),0);
   }
   if(m.type==='cancel')setTimeout(()=>(window as any).viewcodeReceive({type:'cancelled'}),0);
  };
 },graph);
 await page.goto('/');
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByText('读取类与方法 20/2000')).toBeVisible();
 await page.getByRole('button',{name:'取消分析',exact:true}).click();
 await expect(page.getByText('已取消分析',{exact:true})).toBeVisible();
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.locator('.vc-flow-picker select')).toHaveValue(graph.entryClassIds[0]);
 await page.locator('.vc-flow-picker select').selectOption('all');
 await expect(page.locator('.vc-class-title',{hasText:'OrderService'})).toHaveCount(1);
});
