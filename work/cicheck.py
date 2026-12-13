import os,re,hashlib,yaml,subprocess
ok=[];bad=[]
def chk(c,msg):
    (ok if c else bad).append(msg)

KO='app/src/main/jni/ko'
names=sorted(os.listdir(KO))
chk(len(names)==9, f"9 modules on disk ({len(names)})")
for n in names:
    b=open(os.path.join(KO,n),'rb').read()
    chk(b[:4]==b'\x7fELF' and b.find(b'vermagic=')>0, f"{n}: ELF+vermagic ({len(b)}B)")
chk(hashlib.md5(open(f'{KO}/dfroot-android12-5.10-vivo.ko','rb').read()).hexdigest()=='4963211949f1634bd974c5d1612c07b7', "vivo md5 matches APK blob")

cm=open('app/src/main/jni/CMakeLists.txt').read()
cmko=sorted(re.findall(r'ko/([\w.\-]+\.ko)',cm))
chk(cmko==names, f"CMakeLists KO_FILES == disk ({len(cmko)})")
chk('OBJECT_DEPENDS' in cm and '${KO_FILES}' in cm, "KO_FILES in OBJECT_DEPENDS")

exp=open('app/src/main/jni/exp.c').read()
inc=sorted(os.path.basename(x) for x in re.findall(r'\.incbin\s+\\?"(ko/[^"\\]+)',exp))
chk(inc==names, f"exp.c .incbin == disk ({len(inc)})")

gi=open('.gitignore').read()
chk('app/src/main/jni/ko/*.ko' not in gi, ".gitignore no longer ignores modules")
ga=open('.gitattributes').read()
chk('-text' in ga and '*.ko' in ga, ".gitattributes keeps *.ko binary")
r=subprocess.run(['git','check-ignore','-v','app/src/main/jni/ko/dfroot-android12-5.10-vivo.ko'],capture_output=True,text=True)
chk(r.returncode!=0, "git check-ignore: module NOT ignored")

wf=yaml.safe_load(open('.github/workflows/build.yml'))
jobs=list(wf['jobs'].keys())
chk(jobs==['build-dfroot'], f"single job, no LKM rebuild ({jobs})")
steps=wf['jobs']['build-dfroot']['steps']
labels=[s.get('name') or s.get('uses') for s in steps]
chk('Verify embedded kernel modules' in labels, "module verification step present")
chk(not any('download-artifact' in (l or '') for l in labels), "no LKM artifact download")
chk('build-lkms' not in open('.github/workflows/build.yml').read(), "no dangling needs: build-lkms")
vr=[s for s in steps if s.get('name')=='Verify embedded kernel modules'][0]['run']
listed=set(re.findall(r'dfroot-[\w.\-]+\.ko',vr))
chk(listed==set(names), f"workflow expected-list == disk ({len(listed)})")

g=open('app/build.gradle.kts').read()
chk('versionName = "1.12"' in g and 'versionCode = 32' in g, "gradle 1.12 / 32")
chk('DirtyFrag 1.12' in open('app/src/main/java/df/root/MainActivity.java').read(), "MainActivity 1.12")
chk('DirtyFrag/1.12' in open('app/src/main/java/df/root/NtscTimeClient.java').read(), "NTSC UA 1.12")

cl=open('CHANGELOG.md').read()
chk('\n## 1.12\n' in cl, "CHANGELOG bare '## 1.12'")

mk=open('Makefile').read()
chk('build-lkms' not in mk, "Makefile no auto LKM rule")
chk('lkms: $(LKM_SRCS)' in mk and 'check-modules' in mk, "Makefile lkms + check-modules")
chk('rm -rf app/src/main/jni/ko' not in mk, "make clean keeps modules")
chk('check-modules $(MODULES)' in mk, "APK depends on module files")

print("PASS", len(ok))
for m in ok: print("  ok", m)
print("FAIL", len(bad))
for m in bad: print("  XX", m)
