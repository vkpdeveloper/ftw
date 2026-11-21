import { createContext, useContext } from 'react'
import type { View } from '../../shared/bridge'

export const NavContext = createContext<(view: View) => void>(() => {})
export const useNavigate = () => useContext(NavContext)
