import { defineConfig } from '@playwright/test';
export default defineConfig({
 testDir:'./tests', workers:1, timeout:45000,
 use:{baseURL:'http://127.0.0.1:5173',headless:true,viewport:{width:1600,height:1000},launchOptions:{executablePath:process.env.VIEWCODE_TEST_BROWSER || (process.platform==='win32' ? 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe' : undefined)}},
 webServer:{command:'npm run dev',url:'http://127.0.0.1:5173',reuseExistingServer:true},
 reporter:'list',
});
