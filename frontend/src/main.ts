import './assets/main.css'

import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import { markdownDirective } from './markdown'
import router from './router'

const app = createApp(App)

app.use(createPinia())
app.use(router)
app.directive('md', markdownDirective)

app.mount('#app')
