import { createApp } from 'vue'
import './style.css'
import Main from './Main.vue'
import router from './router'

const app = createApp(Main)
app.use(router)
app.mount('#app')

// 任意接口返回 401 时回到登录页
window.addEventListener('wb:unauthorized', () => {
  const current = router.currentRoute.value
  if (current.meta && current.meta.requiresAuth) {
    router.push({ name: 'Login', query: { redirect: current.fullPath } })
  }
})
