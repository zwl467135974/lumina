/**
 * 用户状态管理
 */
import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import type { UserInfo } from '@/types/api'
import { login as loginApi, getUserInfo, logout as logoutApi } from '@/api/modules/user'
import { setToken, removeToken } from '@/utils'
import { getUserMenus, type MenuVO } from '@/api/modules/menu'

export const useUserStore = defineStore('user', () => {
  const token = ref<string>('')
  const userInfo = ref<UserInfo | null>(null)
  const menus = ref<MenuVO[]>([])

  /**
   * 是否已登录
   */
  const isLoggedIn = computed(() => !!token.value)

  /**
   * 登录
   */
  const login = async (username: string, password: string, tenantCode?: string) => {
    // 留空的租户编码不发送：由服务端按访问域名识别，仍未识别则登录平台租户
    const res = await loginApi({ username, password, tenantCode: tenantCode?.trim() || undefined })
    token.value = res.data.token
    setToken(res.data.token)
    // 后端 LoginVO 是扁平结构（roles/permissions 在顶层），直接作为 userInfo
    userInfo.value = res.data as any
    await loadMenus()
  }

  /**
   * 加载动态菜单
   */
  const loadMenus = async () => {
    try {
      const res = await getUserMenus()
      menus.value = res.data || []
    } catch {
      menus.value = []
    }
  }

  /**
   * 获取用户信息
   */
  const getUserInfoAction = async () => {
    const res = await getUserInfo()
    userInfo.value = res.data
    await loadMenus()
  }

  /**
   * 清除本地登录态（不调用接口）
   *
   * 用于服务端已让当前会话失效的场景：修改密码后、被强制下线后——此时再调登出接口只会得到 401/503
   */
  const clearSession = () => {
    token.value = ''
    removeToken()
    userInfo.value = null
    menus.value = []
  }

  /**
   * 登出：服务端登出失败（网络、503）也不阻塞本地清理与跳转
   */
  const logout = async () => {
    try {
      await logoutApi()
    } catch {
      // 服务端未能登记登出时 Token 仍会在有效期后失效；本地状态必须照常清除
    } finally {
      clearSession()
    }
  }

  return {
    token,
    userInfo,
    menus,
    isLoggedIn,
    login,
    loadMenus,
    getUserInfoAction,
    logout,
    clearSession
  }
}, {
  persist: {
    key: 'lumina-user',
    storage: localStorage,
    paths: ['token', 'userInfo', 'menus']
  }
})
