import React from 'react'
import { createRoot } from 'react-dom/client'
import App from './App.jsx'
import { installObs } from './lib/obs.js'
import './index.css'

// 先装观测，再渲染：这样首屏加载期的异常也能被抓到
installObs()

createRoot(document.getElementById('root')).render(<App />)
