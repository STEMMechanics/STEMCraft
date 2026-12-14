// Run against a STEMCraft server with an accessible editor, or rendered page fixtures.
const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const base = process.env.EDITOR_TEST_URL || 'http://localhost:8950';

(async () => {
  const browser = await chromium.launch({
    executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,args:['--no-sandbox']
  });
  try {
    const page = await browser.newPage();
    const styles = () => page.locator('.topbar h1').evaluate(node => {
      const heading = getComputedStyle(node);
      const body = getComputedStyle(document.body);
      return [heading.fontFamily,heading.fontSize,heading.color,body.backgroundColor];
    });
    for (const width of [390,1100]) {
      await page.setViewportSize({width,height:800});
      await page.goto(base+'/editor');
      const editorStyle = await styles();

      await page.goto(base+'/');
      assert.deepEqual(await styles(),editorStyle);
      await page.getByRole('link',{name:'Open editor',exact:true}).waitFor();
      assert.equal(await page.getByRole('link',{name:'Join the server'}).getAttribute('href'),'#connect');
      await page.getByRole('link',{name:'Server status'}).waitFor();
      assert.equal(await page.locator('.landing-art').evaluate(node=>node.complete && node.naturalWidth>0),true);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth <= innerWidth),true);

      await page.goto(base+'/editor/block-reference');
      assert.deepEqual(await styles(),editorStyle);
      const search = page.getByRole('searchbox',{name:'Find a block'});
      await search.fill('wait');
      await page.getByRole('rowheader',{name:/^wait/i}).first().waitFor();
      const input = await search.evaluate(node=>{
        const css=getComputedStyle(node);
        return [css.fontFamily,css.borderRadius,css.borderTopStyle];
      });
      assert.deepEqual(input,[editorStyle[0],'9px','solid']);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth <= innerWidth),true);
      const canScrollTable = await page.locator('.reference-table').evaluate(node=>node.scrollWidth > node.clientWidth);
      assert.equal(canScrollTable,width===390);
    }
    console.log('Landing and reference match the editor at desktop and mobile widths; reference search and links work.');
  } finally {
    await browser.close();
  }
})().catch(error=>{console.error(error);process.exitCode=1;});
