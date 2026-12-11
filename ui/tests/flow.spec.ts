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
   if(message.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',projectName:g.projectName,modules:[{name:'order-service',sourceRoots:1}]}),0);
   if(message.type==='analyze')setTimeout(()=>(window as any).viewcodeReceive({type:'analysis',graph:g}),0);
  };
 },graph);
 await page.goto('/');
 await expect(page.getByRole('button',{name:'开始分析',exact:true})).toBeVisible();
 await expect(page.getByRole('combobox',{name:'显示入口'})).toBeDisabled();
 await expect(page.getByRole('combobox',{name:'显示入口'})).toContainText('分析后可选择入口');
 await expect(page.getByRole('combobox',{name:'显示入口'})).toHaveAttribute('title',/不改变源码扫描范围/);
 expect((await page.evaluate(()=>(window as any).sent)).some((m:any)=>m.type==='analyze')).toBe(false);
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('combobox',{name:'显示入口'})).toBeEnabled();
 await expect(page.getByRole('button',{name:'展开 OrderService',exact:true})).toBeVisible();
 await expect(page.locator('.vc-method')).toHaveCount(0);
 await expect(page.locator('.vc-class-title',{hasText:'OrderService'})).toHaveCount(1);
 await expect(page.locator('.vc-class-title',{hasText:'OrderBatchJob'})).toHaveCount(1);
 await page.waitForTimeout(500);
 const beforeExpand=await page.locator('.react-flow__viewport').evaluate(el=>getComputedStyle(el).transform);
 const serviceBefore=await page.getByRole('button',{name:'展开 OrderService',exact:true}).boundingBox();
 await page.screenshot({path:'../build/verification/collapsed.png'});
 await page.getByRole('button',{name:'展开 OrderService',exact:true}).click();
 await page.waitForTimeout(400);
 expect(await page.locator('.react-flow__viewport').evaluate(el=>getComputedStyle(el).transform)).toBe(beforeExpand);
 const serviceAfter=await page.getByRole('button',{name:'收起 OrderService',exact:true}).boundingBox();
 expect(Math.abs(serviceAfter!.x-serviceBefore!.x)).toBeLessThan(1);
 expect(Math.abs(serviceAfter!.y-serviceBefore!.y)).toBeLessThan(1);
 await page.getByRole('button',{name:/展开 createOrder\(/}).click();
 await page.waitForTimeout(350);
 expect(await page.locator('.react-flow__viewport').evaluate(el=>getComputedStyle(el).transform)).toBe(beforeExpand);
 await page.locator('.react-flow__controls-fitview').click();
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
 await expect(page.locator('.vc-internal-tag').first()).toHaveText('内部方法');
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

test('focus hides unrelated methods and callers without losing shared direct callers',async({page})=>{
 await page.addInitScript((g)=>{
  (window as any).sent=[];(window as any).viewcodeHostReady=true;
  (window as any).viewcodeSendToHost=(m:any)=>{
   (window as any).sent.push(m);
   if(m.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',modules:[{name:'order-service',sourceRoots:1}]}),0);
   if(m.type==='analyze')setTimeout(()=>(window as any).viewcodeReceive({type:'analysis',graph:g}),0);
  };
 },graph);
 await page.goto('/');
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('button',{name:'展开 OrderService',exact:true})).toBeVisible();
 await page.waitForTimeout(500);
 await page.getByRole('button',{name:'展开 OrderService',exact:true}).click();
 await expect(page.getByRole('button',{name:/聚焦方法 findOrder\(/})).toBeVisible();
 await page.getByRole('button',{name:/聚焦方法 findOrder\(/}).click();
 await expect(page.getByRole('button',{name:'退出聚焦',exact:true})).toBeVisible();
 await expect(page.locator('.vc-class-title',{hasText:'OrderBatchJob'})).toHaveCount(0);
 await expect(page.locator('.vc-class-title',{hasText:'InventoryClient'})).toHaveCount(0);
 await expect(page.locator('.vc-method-name',{hasText:'createOrder('})).toHaveCount(0);
 await expect(page.locator('.vc-class-title',{hasText:'OrderController'})).toHaveCount(1);
 await page.getByRole('button',{name:'退出聚焦',exact:true}).click();
 await expect(page.locator('.vc-class-title',{hasText:'OrderBatchJob'})).toHaveCount(1);
 await page.getByRole('button',{name:'聚焦类 OrderService',exact:true}).click();
 await expect(page.locator('.vc-focus-status')).toContainText('OrderService');
 await expect(page.locator('.vc-class-title',{hasText:'OrderBatchJob'})).toHaveCount(1);
});

test('real PSI loops render paired boundaries, nested indentation and no internal edges',async({page})=>{
 const loops=JSON.parse(fs.readFileSync('../build/verification/loops-graph.json','utf8'));
 await page.addInitScript((g)=>{
  (window as any).viewcodeHostReady=true;
  (window as any).viewcodeSendToHost=(m:any)=>{
   if(m.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',modules:[{name:'loop-service',sourceRoots:1}]}),0);
   if(m.type==='analyze')setTimeout(()=>(window as any).viewcodeReceive({type:'analysis',graph:g}),0);
  };
 },loops);
 await page.goto('/');
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('button',{name:'展开 LoopFlow',exact:true})).toBeVisible();
 await page.waitForTimeout(500);
 await page.getByRole('button',{name:'展开 LoopFlow',exact:true}).click();
 await page.getByRole('button',{name:'展开 run()',exact:true}).click();
 await expect(page.locator('.vc-loop-marker.start')).toHaveCount(4);
 await expect(page.locator('.vc-loop-marker.end')).toHaveCount(4);
 await expect(page.locator('.vc-call[data-loop-depth="2"]').first()).toBeVisible();
 await expect(page.locator('.react-flow__edge')).toHaveCount(0);
 const callList=page.locator('.vc-call-list');
 const rows=await callList.locator(':scope > div').evaluateAll(items=>items.map(el=>({
  boundary:el.getAttribute('data-loop-boundary'),depth:el.getAttribute('data-loop-depth'),left:parseInt(getComputedStyle(el).paddingLeft),text:el.textContent,
 })));
 const before=rows.find(r=>r.text?.includes('before()'))!;
 const nested=rows.find(r=>r.depth==='2')!;
 const after=rows.find(r=>r.text?.includes('after()'))!;
 expect(nested.left).toBeGreaterThan(before.left);
 expect(after.left).toBe(before.left);
 await page.locator('.react-flow__controls-fitview').click();
 await page.waitForTimeout(400);
 await page.screenshot({path:'../build/verification/loop-groups.png'});
});

test('noise filtering can restore hidden calls without rescanning',async({page})=>{
 const noise=structuredClone(graph);
 const create=noise.classes.find((c:any)=>c.name==='OrderService').methods.find((m:any)=>m.name==='createOrder');
 create.calls.push({id:'log-noise',label:'log.info()',kind:'CALL',order:create.calls.length,line:20,external:true,noiseReason:'日志调用'});
 await page.addInitScript((g)=>{
  (window as any).sent=[];(window as any).viewcodeHostReady=true;
  (window as any).viewcodeSendToHost=(m:any)=>{
   (window as any).sent.push(m);
   if(m.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',modules:[{name:'order-service',sourceRoots:1}]}),0);
   if(m.type==='analyze')setTimeout(()=>(window as any).viewcodeReceive({type:'analysis',graph:g}),0);
  };
 },noise);
 await page.goto('/');
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('button',{name:'展开 OrderService',exact:true})).toBeVisible();
 await page.waitForTimeout(500);
 await page.getByRole('button',{name:'展开 OrderService',exact:true}).click();
 await page.getByRole('button',{name:/展开 createOrder\(/}).click();
 await expect(page.locator('.vc-call-name',{hasText:'log.info()'})).toHaveCount(0);
 await page.getByRole('button',{name:'已过滤简单调用',exact:true}).click();
 await expect(page.locator('.vc-call-name',{hasText:'log.info()'})).toHaveCount(1);
 await page.getByRole('button',{name:'显示全部调用',exact:true}).click();
 await expect(page.locator('.vc-call-name',{hasText:'log.info()'})).toHaveCount(0);
 expect((await page.evaluate(()=>(window as any).sent)).filter((m:any)=>m.type==='analyze')).toHaveLength(1);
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
   if(m.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',projectName:'Large project',modules:[{name:'order-service',sourceRoots:1}]}),0);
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
 await expect(page.getByRole('combobox',{name:'分析模块'})).toBeDisabled();
 await expect(page.getByRole('button',{name:'刷新模块',exact:true})).toBeDisabled();
 await page.getByRole('button',{name:'取消分析',exact:true}).click();
 await expect(page.getByText('已取消分析',{exact:true})).toBeVisible();
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('combobox',{name:'显示入口'})).toHaveValue(graph.entryClassIds[0]);
 await page.getByRole('combobox',{name:'显示入口'}).selectOption('all');
 await expect(page.locator('.vc-class-title',{hasText:'OrderService'})).toHaveCount(1);
});

test('chooses one module before scanning, clears stale results and refreshes module metadata',async({page})=>{
 await page.addInitScript((g)=>{
  (window as any).sent=[];(window as any).viewcodeHostReady=true;
  (window as any).viewcodeSendToHost=(m:any)=>{
   (window as any).sent.push(m);
   if(m.type==='ready')setTimeout(()=>(window as any).viewcodeReceive({type:'init',projectName:'Multi service',modules:[{name:'order-service',sourceRoots:1},{name:'payment-service',sourceRoots:1}]}),0);
   if(m.type==='analyze')setTimeout(()=>(window as any).viewcodeReceive({type:'analysis',graph:{...g,moduleName:m.moduleName}}),0);
   if(m.type==='refreshModules')setTimeout(()=>(window as any).viewcodeReceive({type:'modules',modules:[{name:'payment-service',sourceRoots:1}]}),0);
  };
 },graph);
 await page.goto('/');
 const modulePicker=page.getByRole('combobox',{name:'分析模块'});
 await expect(modulePicker).toBeEnabled();
 await expect(page.getByRole('button',{name:'开始分析',exact:true})).toBeDisabled();
 expect((await page.evaluate(()=>(window as any).sent)).some((m:any)=>m.type==='analyze')).toBe(false);
 await modulePicker.selectOption('order-service');
 await expect(page.getByRole('combobox',{name:'显示入口'})).toBeDisabled();
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('button',{name:'展开 OrderService',exact:true})).toBeVisible();
 await modulePicker.selectOption('payment-service');
 await expect(page.locator('.vc-class')).toHaveCount(0);
 await expect(page.getByRole('combobox',{name:'显示入口'})).toBeDisabled();
 await expect(page.getByText('仅分析 payment-service 的内部调用；模块外调用保留边界标记。')).toBeVisible();
 await page.getByRole('button',{name:'开始分析',exact:true}).click();
 await expect(page.getByRole('button',{name:'展开 OrderService',exact:true})).toBeVisible();
 const sent=await page.evaluate(()=>(window as any).sent);
 expect(sent.filter((m:any)=>m.type==='analyze').map((m:any)=>m.moduleName)).toEqual(['order-service','payment-service']);
 await page.getByRole('button',{name:'刷新模块',exact:true}).click();
 await expect(page.locator('.vc-class')).toHaveCount(0);
 await expect(modulePicker.locator('option')).toHaveCount(2);
 await expect(modulePicker).toHaveValue('payment-service');
});
