import { expect, test } from "@playwright/test";

test("opens scoped Run diagnostics from Active Runs and exposes no execution controls", async ({
  page,
}) => {
  await page.goto("/e2e/fixture.html");
  await page.getByRole("button", { name: /実行中の作業/ }).click();
  await page.getByRole("button", { name: "Run 診断", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Run 診断" })).toBeVisible();
  await page
    .getByRole("combobox", { name: "プロジェクト", exact: true })
    .selectOption("p");
  await page
    .getByRole("combobox", { name: "診断の範囲" })
    .selectOption("session:session");
  await page.getByRole("button", { name: /承認待ち/ }).click();
  await expect(page.getByText("承認待ち", { exact: true })).toHaveCount(2);
  await expect(page.getByText("計測記録なし・理由不明")).toBeVisible();
  await expect(page.getByText("開始イベントは未観測です。")).toBeVisible();
  await expect(page.getByText("受信中", { exact: true })).toBeVisible();
  await expect(page.getByText(/壁時計の参考値/)).toBeVisible();
  await expect(
    page.getByRole("button", { name: "停止", exact: true }),
  ).toHaveCount(0);
  await expect(
    page.getByRole("button", { name: "再開", exact: true }),
  ).toHaveCount(0);
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBe(true);
  await page.getByRole("button", { name: "実行中の作業に戻る" }).click();
  await expect(
    page.getByRole("heading", { name: "実行中の作業" }),
  ).toBeVisible();
});
