# Jalankan dari folder SystemUIPlugin_src:  python3 apply_k6j.py
import sys
p = 'smali/k6/j.smali'
s = open(p).read()
if 'BarsView' in s:
    sys.exit('sudah dipatch')
old = '''    new-instance v11, Lcom/airbnb/lottie/LottieAnimationView;

    invoke-virtual/range {p0 .. p0}, Landroid/view/View;->getContext()Landroid/content/Context;

    move-result-object v12

    invoke-direct {v11, v12}, Lcom/airbnb/lottie/LottieAnimationView;-><init>(Landroid/content/Context;)V

    invoke-virtual {v0, v9, v2, v11}, Lk6/j;->L(Ll6/w;ILcom/airbnb/lottie/LottieAnimationView;)V
'''
new = '''    invoke-virtual/range {p0 .. p0}, Landroid/view/View;->getContext()Landroid/content/Context;

    move-result-object v12

    invoke-static {v12, v9}, Lcom/noots/vis/BarsView;->create(Landroid/content/Context;Ljava/lang/Object;)Lcom/airbnb/lottie/LottieAnimationView;

    move-result-object v11

    invoke-virtual {v0, v9, v2, v11}, Lk6/j;->L(Ll6/w;ILcom/airbnb/lottie/LottieAnimationView;)V
'''
n = s.count(old)
if n != 1:
    sys.exit('blok tidak ketemu pas 1x (ketemu %d), file tidak diubah' % n)
open(p, 'w').write(s.replace(old, new))
print('ok')
