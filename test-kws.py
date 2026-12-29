import sherpa_onnx as s, numpy as np, sys
k=s.KeywordSpotter(tokens='out/assets/tokens.txt',encoder='out/assets/encoder.onnx',decoder='out/assets/decoder.onnx',joiner='out/assets/joiner.onnx',keywords_file='phone/keywords.txt',keywords_score=2.2,keywords_threshold=.21)
for path in sys.argv[1:]:
 st=k.create_stream(); data=np.fromfile(path,dtype='<i2').astype(np.float32)/32768; found=0
 for i in range(0,len(data),1280):
  st.accept_waveform(16000,data[i:i+1280])
  while k.is_ready(st):
   k.decode_stream(st)
   if k.get_result(st):found+=1;k.reset_stream(st)
 print(path,found)
