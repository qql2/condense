---
tags:
  - （电脑-PC-桌面端-计算机）成员-/（电脑-PC-桌面端-计算机）方法-（电脑-PC-桌面端-计算机）函数-（电脑-PC-桌面端-计算机）功能 属性-变量 监听器-侦听器-监测器 文件-文档-txt文件-笔记 API-webAPI-应用接口程序 策略-安排 （电脑-PC-桌面端-计算机）应用-软件-程序-app 网站-网页端-web端-web应用-webAPP #导入的同义词
dg-publish: "true"
---
# 适用范围:
## 1. 缺点:
1. 同一个选项属性api内容里面有多个[[Vue 组件内容中的不同逻辑|不同逻辑]]的内容混在一起
	1. 因为选项属性api只能声明一次
2. 同一逻辑的相关内容被分散到不同位置
	1. 因为同一个逻辑需要用到不同的Vue功能, 所以只能把代码放到不同的选项属性api中
	2. 因为选项属性api中有其他不同逻辑的代码, 导致相同逻辑的代码之间隔着其他不同逻辑的代码
# 梗概:
使用**只能声明一次**的选项**属性api**来使用**同一种Vue功能**
# 组件选项中的选项api:
这些api主要适用于[[Vue 组件内容的安排方式#^710f56|选项式api的安排方式]]
1. 除了setup()方法
## 1. data()方法: 变量池
child::[[Vue data()选项]]
## 2. computed对象: 带逻辑的变量接口
child::[[Vue computed选项]]
## 3. method方法: 自定义方法
child::[[Vue method选项]]
## 4. template属性: 组件核心
child::[[Vue 组件模板]]
## 5. props属性: 组件形参
child::[[Vue props选项]]
## 6. components对象: 子组件
child::[[Vue components选项 创建子组件]]
## 7. provide方法: 暴露变量给**所有后代**组件
child::[[Vue provide()选项 暴露变量给后代组件]]
## 8. inject数组: 接受**父代**所暴露的变量
child::[[Vue inject数组选项 接受父代所暴露的变量]]
## 9. created方法: 生命周期钩子函数
child::[[Vue created方法选项]]
## 10. watch含方法的对象: 变量监听器
child::[[Vue watch选项 侦听器]]
## 11. setup方法: 组合式api的容器
child::[[Vue setup方法]]