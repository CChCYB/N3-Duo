// Open the shipped offline page with synthetic desktop and phone readings.
import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)('playwright');
const browser=await chromium.launch({
  ...(process.env.N3_TEST_CHROME?{executablePath:process.env.N3_TEST_CHROME}:{channel:'chrome'}),
  args:['--disable-background-networking','--disable-audio-output']
});
try{
  const page=await browser.newPage();
  const issues=[];
  page.on('pageerror',e=>issues.push(e.message));
  await page.route(/^https?:/,r=>{issues.push('Unexpected external request');return r.abort();});
  await page.goto(new URL('../../帧率诊断.html',import.meta.url).href);
  const paste=async text=>{
    await page.evaluate(()=>document.querySelector('#copy').open=true);
    await page.fill('#paste',text);
  };
  const values=()=>page.evaluate(()=>[document.querySelector('#hz'),...document.querySelectorAll('#rows input')].map(e=>e.valueAsNumber));
  const sample=(read,sent,received,decoded,shown)=>[
    '864 × 1920  ·  目标 120 帧/秒  ·  18.5 Mbps',
    '采集 '+read+'  ·  编码 '+sent+'  ·  待回执 2',
    '接收 '+received+'  ·  解码 '+decoded+'  ·  提交 '+shown,
    '投影显示  240 Hz  ·  录屏 120 Hz',
    '回执 26 ms  ·  合并 1 帧',
    '媒体播放中，内录持续静音  ·  48 kHz 立体声'
  ].join('\n');
  await paste('映页 1.6.1 · 手机直连\n切回前（约 2 秒前）\n'+sample(119,68,66.8,66,65)+'\n当前\n'+sample(2,1,1,1,1));
  assert.equal(await page.inputValue('#sender'),'phone');
  assert.deepEqual(await values(),[240,120,119,68,66.8,66,65]);
  assert.match(await page.innerText('#headline'),/编码/);
  assert(await page.isVisible('#mobileHelp'));
  await paste(sample(120,120,120,120,119));
  assert.match(await page.innerText('#headline'),/手机目标/);
  const smooth=(n,added,total,limit)=>sample(n,n,n,n,n)+'\n补帧 +'+added+'  ·  合计输出 '+total+'  ·  上限 '+limit+' 帧/秒';
  await paste(smooth(60,178.3,238.2,240));
  assert.deepEqual(await values(),[240,120,60,60,60,60,60]);
  assert.match(await page.innerText('#headline'),/采集偏低/);
  assert.match(await page.innerText('#motionStats'),/238.2.*178.3/);
  await paste(smooth(120,115.1,234.3,240)+'\n原图输出 119.2 帧/秒  ·  轻量补帧\n接收端首帧 166 ms  ·  原图处理 4.7 ms');
  assert.match(await page.innerText('#motionStats'),/119.2.*轻量.*166.*4.7/);
  assert.doesNotMatch(await page.innerText('#advice'),/开启运动补帧/);
  await paste(smooth(120,115.1,234.3,240)+'\n\n15 秒流畅度自检\n1920 × 1080  ·  240 Hz  ·  13 次读数\n投影应用输出中位数 236.6 帧/秒\n最低一轮 214.2 帧/秒\n平均采集 119.4  ·  原图 117.2  ·  补帧 118.8\n回执中位数 23 ms  ·  最高一轮 74 ms');
  assert.match(await page.textContent('#result'),/自检.*236.6.*214.2.*23 ms.*74 ms/);
  const active=smooth(120,120,240,240).replace('合计输出','合计提交');
  const receipt='\n系统呈现 116.4 帧/秒  ·  最大间隔 16.7 ms\n接收端原图呈现 15.2 ms  ·  最慢 34.1 ms\n丢弃 4  ·  未确认 6\n系统合成 120.0 Hz';
  const longRun='\n\n60 秒流畅度自检\n1920 × 1080  ·  240 Hz  ·  58 次读数\n投影应用提交中位数 240.0 帧/秒\n最低一轮 218.4 帧/秒\n平均采集 119.9  ·  原图 119.6  ·  补帧 120.0\n系统呈现平均 225.7  ·  最低一轮 119.2 帧/秒\n确认 13091 帧（含补帧 6607） ·  58.0 秒\n最大间隔 20.8 ms  ·  丢弃 42  ·  未确认 32\n接收端原图呈现平均 14.5 ms  ·  最慢 42.3 ms\n系统合成最低 120.0 Hz\n呈现记录不完整，无法确认稳定性。';
  await paste(active+receipt+longRun);
  assert.deepEqual(await values(),[240,120,120,120,120,120,120]);
  assert.match(await page.innerText('#motionStats'),/系统呈现.*116.4.*16.7.*未确认.*6/);
  assert.match(await page.innerText('#motionStats'),/15.2.*34.1/);
  assert.match(await page.innerText('#smoothStats'),/60 秒.*58 次.*225.7.*119.2.*20.8.*42.*32.*14.5.*42.3/);
  assert.match(await page.innerText('#smoothStats'),/不完整/);
  await paste(active+'\n系统呈现暂无读数'+longRun.replace('60 秒流畅度自检','300 秒流畅度自检').replace('58 次读数','298 次读数'));
  assert.match(await page.innerText('#smoothStats'),/300 秒.*298 次/);
  assert.match(await page.innerText('#motionStats'),/暂无读数/);
  assert.doesNotMatch(await page.innerText('#motionStats'),/116.4|225.7/);
  const trace=longRun.replace('系统呈现平均','平均编码 118.5  ·  接收 117.2  ·  解码 116.7\n系统呈现平均')
    .replace('接收端原图呈现平均','长间隔 6 / 13091 次（超过 6.25 ms）\n接收端原图呈现平均');
  await paste(active+receipt.replace('未确认 6','未确认 0')+trace);
  assert.match(await page.innerText('#smoothStats'),/编码.*118.5.*117.2.*116.7.*长间隔.*6.*13091/);
  assert.match(await page.innerText('#headline'),/系统合成/);
  await paste(active+receipt);
  assert.doesNotMatch(await page.innerText('#headline'),/系统合成/);
  await paste(active+longRun.replace('58 次读数','9999 次读数'));
  assert(!(await page.isVisible('#smoothStats')));
  await paste(smooth(120,120,180,240)+'\n原图输出 60 帧/秒');
  assert.doesNotMatch(await page.textContent('#result'),/236.6/);
  assert.match(await page.innerText('#motionStats'),/原图.*跳过/);
  await paste(sample(119,119,119,118,117)+'\n原图先行，正在准备补帧\n接收端首帧 92 ms');
  assert.match(await page.innerText('#motionStats'),/准备.*92/);
  await paste('手机直连 切回前 '+smooth(120,0,119,120)+' 当前 '+smooth(60,180,240,240));
  assert.match(await page.innerText('#motionStats'),/119.*调至 120/);
  await paste(sample(120,120,120,120,119)+' 已切回原生直连');
  assert.match(await page.innerText('#motionStats'),/回退原生/);
  await paste(sample(120,120,120,120,119));
  assert(!(await page.isVisible('#motionStats')));
  await paste('手机直连 采集 33 编码 31 待回执 0');
  assert.match(await page.innerText('#bad'),/未识别/);
  assert.deepEqual(await values(),[240,120,120,120,120,120,119]);
  await paste('手机兼容 采集 26 发送 25');
  assert.match(await page.innerText('#bad'),/兼容/);
  await paste('互动直连 1920 × 1080 / 240 帧\n投影显示 240 Hz\n采集 238 → 发送 236 → 接收 234 → 解码 119 → 提交 118');
  assert.equal(await page.inputValue('#sender'),'pc');
  assert.deepEqual(await values(),[240,240,238,236,234,119,118]);
  assert.match(await page.innerText('#headline'),/接收速度高于解码/);
  await page.click('#net');await page.click('#rx');
  await page.selectOption('#sender','phone');
  for(const width of [1280,390,320]){
    await page.setViewportSize({width,height:800});
    await page.waitForTimeout(120);
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'overflow at '+width);
  }
  assert.deepEqual(issues,[]);
  console.log('PASS offline dual-source diagnosis, background readings, invalid data, chart and mobile layout');
}finally{await browser.close();}
