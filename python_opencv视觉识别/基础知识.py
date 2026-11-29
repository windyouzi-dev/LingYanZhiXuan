# me = "hello world"
# print(me)

# a =100 #不用初始化,直接用
# print(f"hello {a}") #字符串

# print("我是人\t我是鬼",end="")
# print("我是人\n默认换行") #默认是end="\n"  

# # a=input() #输入的 最简写法
# in_=input("请输入文本 ") #默认输入是字符串类型
# print(f"刚才输入的是 {in_}")
# in_=int(in_)         #字符 转 整数
# print("in_+1= ",in_+1, 2>1) #输出只是把不同的东西拼起来,中间用,分割

# import random
# a=random.randint(1,100) #1-100的整数,含1和100
# b=random.uniform(1,100) #1-100的任何数,含1和100和小数
# c=random.random()       #0-1的小数,包含0,不含1
# print("a=",a,"b=",b,"c=",c)

# d=20
# d+=1    #不需要声明类型，但必须先赋值
# d/=2    #自动变成浮点数
# print("d=",d)
# d=d**2  #等价d**=2 *(乘) **(平方)
# print("d^2=",d)

# #逻辑运算 and or not  与或非
# a=False
# b=True
# c=a and b
# d=a or b
# e=not a
# print("a and b= ",c,"a or b= ",d,"not a=",e,)   #Python 允许尾部逗号

# s1="O"
# s2="H"
# s3="HH"
# o1=s1+s2    #OH 字符串也可以拼接或相乘
# o2=s2*2     #HH    
# o3=s1+s2*3  #OHHH
# o4=o2+o3    #HHOHHH
# print(o1,o2,o3,o4)

# #两种循环 while循环和for循环
# a=0
# while a<10:                                  # while 循环的结构
#     print(f"第{a+1}次循环中a={a}")#数字转字符串# while 条件:
#     a+=1;                                    #     循环体
#     if a==5:
#         print("第五次添加输出")
#         continue
#         print(555)

# for i in range(10): #0-9
#     print(f"{i}次输出")

# #字符串[起始:结束:步长]----字符串的切片
string="Hello World"    #0123456789 10 
# a=string[::-1] 
# b=string[3::1]
# c=string[0:1]   #步长可省略 起始结束--左闭右开
# print(c)

# a=string.replace("World","Man")
# print("a=",a,sep='')   #等于print(f"a={a}")     sep=''可以控制分隔符是什么,默认是一个空格,
# print(f"a={a}")

# b=0
# a=[1,False,"Hello",b,[1,2]]     #1 这是列表(list),里面不局限类型和数量

# a={2,5,6,51,1,56,8,6,2,5}         #2这是集合  数字是不重复的,无序的
# b=[2,5,6,51,1,56,8,6,2,5]           
# # b.sort()        #直接修改排序 (仅限列表能用)
# # a=sorted(a)     #sorted是由返回值的,排序
# # b=sorted(b)
# print(b)

# Beijing=(39,116)    #3 元组 一旦建立值不能改变
# student_01={"name":"张三","age":25} #4 字典 由键值对组成
# print(student_01.keys())    #输出字典的键
# print(student_01.values())  #输出字典的值
# print(student_01.items())   #输出字典的键值

# for k,v in student_01.items():#元组拆包
#     print(k)
#     print(v)

# a={}        #空字典
# b =set()    #空集合

# student_01["name"] = "na" #更改字典键
# del student_01["age"]      #删除年龄键
# student_01.clear()         #清空字典
# del student_01             #删除字典

# def day():                  #定义函数
#     print("day程序1")
#     print("day程序2")
# day()

# def re():
#     return 1,2
# a=re(); #一个值接收多个返回值,构成元组
# print(a)    #(1,2)
# b,c=re()    #多个的时候就自动拆分元组了---元组的拆包
# print(b,c,sep=' ')  #1 2  集合 列表 元组 字典都可以拆包

# def more_args(n,*args): #多参数
#     print(n)
#     for i in args:
#         print(i,end='') #Python里面的"和'是等价的,当" what's it "时里面的'不用写成\'来转义

# more_args(1,2,3,4,5)

# def a(n,age=18,*args,**kwargs): #*args：可变位置参数，用于接收任意数量的额外位置参数，会以    元组 形式存储。
#                                 #**kwargs：关键字参数，用于接收任意数量的额外关键字参数，会以 字典 形式存储。
#                                 #kw → keyword（关键字）
#     if age >=18:
#         print(n)
#         for i in args:
#             print(i)
#     else:
#         print("no!")
#         print(kwargs["ns"])
#         print(kwargs["nt"])

# a(1,1,2,3,3,4,5,ns=15,nt=16)