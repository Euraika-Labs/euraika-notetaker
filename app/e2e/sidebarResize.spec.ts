import { _electron as electron, expect, test } from '@playwright/test'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

test('drags the sidebar edge wider and narrower, keeps the width, and resets it on a double-click', async () => {
  const app = await electron.launch({ args: [join(import.meta.dirname, '../out/main/index.js')], env: {
    ...process.env, YOGURT_FAKE: '1', YOGURT_USER_DATA: mkdtempSync(join(tmpdir(), 'yogurt-sidebar-resize-')),
  } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()
    if (await page.getByTestId('sidebar-expand').count()) await page.getByTestId('sidebar-expand').click()
    const edge = page.getByTestId('sidebar-resize')
    await expect(edge).toBeVisible()
    const widths = () => page.evaluate(() => ({
      sidebar: Math.round(document.getElementById('workspace-sidebar')!.getBoundingClientRect().width),
      page: Math.round(document.querySelector('.workspace-content')!.getBoundingClientRect().left),
    }))
    const drag = async (by: number) => {
      const box = (await edge.boundingBox())!
      const x = box.x + box.width / 2, y = box.y + box.height / 2
      await page.mouse.move(x, y)
      await page.mouse.down()
      await page.mouse.move(x + by / 2, y, { steps: 4 })
      await page.mouse.move(x + by, y, { steps: 4 })
      await page.mouse.up()
    }
    expect(await widths()).toEqual({ sidebar: 208, page: 208 })
    await expect(edge).toHaveCSS('cursor', 'col-resize')

    // the sidebar and the page follow the pointer
    await drag(100)
    await expect.poll(widths).toEqual({ sidebar: 308, page: 308 })
    await expect(edge).toHaveAttribute('aria-valuenow', '308')
    // and stop at the widest and narrowest
    await drag(400)
    await expect.poll(widths).toEqual({ sidebar: 420, page: 420 })
    await drag(-600)
    await expect.poll(widths).toEqual({ sidebar: 180, page: 180 })

    // the width is kept for the next visit
    await drag(120)
    await page.reload()
    await expect(page.getByTestId('home')).toBeVisible()
    await expect.poll(widths).toEqual({ sidebar: 300, page: 300 })

    // a double-click puts it back; the arrow keys step it
    await edge.dblclick()
    await expect.poll(widths).toEqual({ sidebar: 208, page: 208 })
    await edge.focus()
    await page.keyboard.press('ArrowRight')
    await expect.poll(widths).toEqual({ sidebar: 224, page: 224 })

    // a hidden sidebar has no edge to drag
    await page.getByTestId('sidebar-collapse').click()
    await expect(edge).toHaveCount(0)
  } finally { await app.close() }
})
