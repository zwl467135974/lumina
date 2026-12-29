/**
 * 样式规范：标准 SCSS 规则 + Vue 单文件组件适配（<style> 块、:deep() / :global() 伪类）
 *
 * 跑 `pnpm stylelint`（CI 门禁）、`pnpm stylelint:fix` 自动修复排版类问题。
 * 纯 CSS 的 <style> 不写 `//` 注释（Vite 会报 Unknown word）——这一条 stylelint 管不到，由 code review 与 build 兜底。
 */
export default {
  extends: ['stylelint-config-standard-scss', 'stylelint-config-recommended-vue/scss'],
  rules: {
    // 类名：项目与 Element Plus 都是 BEM（块__元素--修饰），段落里允许驼峰（Element Plus 的 closeBtn / menuItem）
    'selector-class-pattern': [
      '^[a-z][a-zA-Z0-9]*(?:-[a-zA-Z0-9]+)*(?:__[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*)*(?:--[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*)*$',
      { message: '类名用 BEM（块__元素--修饰），段落之间用连字符' },
    ],
    // CSS 变量：自己的 --lumina-* 用连字符；覆盖 Element Plus 的变量要原样照抄它们的名字（含驼峰段，如 menuItem）。
    // 规则拿去匹配的是去掉 "--" 之后的名字
    'custom-property-pattern': [
      '^[a-z][a-zA-Z0-9]*(?:-[a-zA-Z0-9]+)*$',
      { message: '自定义属性名用连字符；覆盖第三方变量时照抄原名' },
    ],
    // 不改成 (width <= 768px) 的区间写法：信创 / 内网的 Chromium 内核常低于 104，区间写法整条媒体查询都不生效
    'media-feature-range-notation': null,
    // Element Plus 的覆盖样式按组件分节书写，节内的先后由"覆盖谁"决定，不按特异性重排
    'no-descending-specificity': null,
    // 这两个前缀还不能去：backdrop-filter 到 Safari 18 才免前缀，background-clip: text 到 Chrome 120 才免前缀
    'property-no-vendor-prefix': [true, { ignoreProperties: ['backdrop-filter', 'background-clip'] }],
  },

  overrides: [
    {
      // 设计令牌按类别分成多个 :root 块（颜色 / 间距 / 字体…），相邻的重复选择器是有意为之
      files: ['src/assets/styles/variables.scss'],
      rules: { 'no-duplicate-selectors': null },
    },
  ],
}
