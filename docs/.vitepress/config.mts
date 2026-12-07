import { defineConfig } from 'vitepress';

export default defineConfig({
  title: 'Orbit',
  description: 'Headless Workspace & Terminal Companion for AI Agent Workspaces',
  base: process.env.BASE_PATH || '/orbit/',
  cleanUrls: true,
  lastUpdated: true,
  head: [
    ['link', { rel: 'icon', type: 'image/svg+xml', href: '/logo.svg' }],
    ['meta', { name: 'theme-color', content: '#6366f1' }],
    ['meta', { property: 'og:type', content: 'website' }],
    ['meta', { property: 'og:title', content: 'Orbit - Headless Workspace & Terminal Companion' }],
    ['meta', { property: 'og:description', content: 'Multiplexed, persistent terminal sessions with GPU-accelerated Web UI and native Android companion.' }]
  ],
  themeConfig: {
    logo: '/logo.svg',
    siteTitle: 'Orbit',
    nav: [
      { text: 'Guide', link: '/guide/what-is-orbit', activeMatch: '/guide/' },
      { text: 'Architecture', link: '/architecture/overview', activeMatch: '/architecture/' },
      { text: 'Android App', link: '/mobile/android-setup', activeMatch: '/mobile/' },
      { text: 'Reference', link: '/reference/configuration', activeMatch: '/reference/' }
    ],
    sidebar: {
      '/guide/': [
        {
          text: 'Introduction',
          items: [
            { text: 'What is Orbit?', link: '/guide/what-is-orbit' },
            { text: 'Getting Started', link: '/guide/getting-started' }
          ]
        },
        {
          text: 'Core Concepts',
          items: [
            { text: 'Multi-Workspace Orchestration', link: '/guide/multi-workspace' },
            { text: 'Addons & Customization', link: '/guide/addons-and-customization' },
            { text: 'GitHub PAT & Auth Routing', link: '/guide/auth-and-tokens' },
            { text: 'Security & Tunneling', link: '/guide/security-and-tunneling' }
          ]
        }
      ],
      '/architecture/': [
        {
          text: 'System Architecture',
          items: [
            { text: 'Architecture Overview', link: '/architecture/overview' },
            { text: 'Orbit Web UI (Vite & xterm)', link: '/architecture/web-ui' },
            { text: 'Orbit Android App (Compose)', link: '/architecture/android-app' }
          ]
        }
      ],
      '/mobile/': [
        {
          text: 'Mobile Companion',
          items: [
            { text: 'Android Setup & Features', link: '/mobile/android-setup' }
          ]
        }
      ],
      '/reference/': [
        {
          text: 'Reference',
          items: [
            { text: 'Configuration Reference', link: '/reference/configuration' },
            { text: 'FAQ & Troubleshooting', link: '/reference/faq' }
          ]
        }
      ]
    },
    socialLinks: [
      { icon: 'github', link: 'https://github.com/JohNan/orbit' }
    ],
    footer: {
      message: 'Released under the Apache-2.0 License.',
      copyright: 'Copyright © 2025-2026 Orbit Contributors'
    },
    search: {
      provider: 'local'
    },
    outline: {
      level: [2, 3]
    }
  }
});
