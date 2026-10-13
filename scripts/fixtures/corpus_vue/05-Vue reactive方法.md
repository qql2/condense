---
tags:
  - 解包-解构 对象-object 变量-值-值的容器-常量-参数 范围-界限 文件-文档-txt文件-笔记 （电脑-PC-桌面端-计算机）成员-/（电脑-PC-桌面端-计算机）方法-（电脑-PC-桌面端-计算机）函数-（电脑-PC-桌面端-计算机）功能 （电脑-PC-桌面端-计算机）应用-软件-程序-app 网站-网页端-web端-web应用-webAPP Object-methods 属性-property 工具-软件 #导入的同义词
dg-publish: "true"
---
# 适用范围:
## 1. 不适用的场景:
1. 对 对象、数组和 `Map`、`Set` 这样的[集合类型](https://developer.mozilla.org/zh-CN/docs/Web/JavaScript/Reference/Global_Objects#%E4%BD%BF%E7%94%A8%E9%94%AE%E7%9A%84%E9%9B%86%E5%90%88%E5%AF%B9%E8%B1%A1) 无效
  1. 解决方案：
    2. 数组作为一个[Vue 响应式引用](Vue%20响应式引用.md)
      1. 当数组增删元素时引发响应式
    3. 每个数组元素都是[响应式变量](响应式变量.md)
      1. 当数组修改元素深层内容的时候，使用该元素的页面也响应式变更
2. 对 `string`、`number` 和 `boolean` 这样的 [原始类型](https://developer.mozilla.org/zh-CN/docs/Glossary/Primitive) 无效 ^f4vdw9
# 梗概:
将一个对象转换为[[Vue 响应式对象|响应式对象]]
1. 属于引用值, 功能等同于ref返回的[[Vue 响应式引用|响应式引用]]
# 实例:
## 1. 将任意对象都转换为响应式对象:
```ts
import { reactive } from 'vue'
interface Obj {
	name1: number,
		name2: number,
		name3: {
				name31: number,
		}
}
let obj:Obj=reactive({//会自动做类型推断,这里是显示标注类型
    name1: 0,
    name2: 666,
    name3: {
        name31: 888,
    }
})
obj.name3.name31++;
console.log(obj.name3.name31);//889
```
## 2. 自动解包对象中的响应式引用:
### 2.1. 之一:
```js
const count = ref(1)
const obj = reactive({ count })

// ref 会被解包
console.log(obj.count === count.value) // true

// 它会更新 `obj.count`
count.value++
console.log(count.value) // 2
console.log(obj.count) // 2

// 它也会更新 `count` ref
obj.count++
console.log(obj.count) // 3
console.log(count.value) // 3
```
### 2.2. 之一:
```js
const count = ref(1)
const obj = reactive({})

obj.count = count

console.log(obj.count) // 1
console.log(obj.count === count.value) // true
```