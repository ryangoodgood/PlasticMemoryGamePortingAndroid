import zipfile, struct, io
p = r"<工作区>\pm-player-full-EX51.apk"
z = zipfile.ZipFile(p)
names = [n for n in z.namelist() if n.startswith("assets/sound/sysse") or n == "assets/sound_info.psb.m.json"]
for n in sorted(names):
    i = z.getinfo(n)
    print("%-46s %8d  stored=%s" % (n, i.file_size, i.compress_type == 0))
for n in ("assets/sound/sysse/cursor.wav","assets/sound/sysse/ok.wav","assets/sound/sysse/cancel.wav"):
    b = z.read(n)
    tag, ch, sr, avg, ba, bits = struct.unpack_from("<HHIIHH", b, 20)
    dsz = struct.unpack_from("<I", b, 40)[0]
    print("%-34s fmt=%d ch=%d sr=%d bits=%d data=%d bytes" % (n, tag, ch, sr, bits, dsz))
