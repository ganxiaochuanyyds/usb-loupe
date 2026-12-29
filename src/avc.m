#import <arpa/inet.h>
#import <ImageIO/ImageIO.h>
#import <Foundation/Foundation.h>
#import <VideoToolbox/VideoToolbox.h>
#import <CoreImage/CoreImage.h>

// There is one camera per viewer. Serialize session changes across reconnects.
// Decode one self-contained Annex B access unit into the existing JPEG mailbox.
static size_t startCode(const uint8_t *p, size_t n, size_t i) {
    for (; i+2<n; i++) if (!p[i] && !p[i+1] && p[i+2]==1) return i;
    return n;
}
static VTDecompressionSessionRef session;
static CMVideoFormatDescriptionRef format;
static CIContext *context;
static NSData *parameterSets;

static void closeDecoder(void) {
    if (session) { VTDecompressionSessionInvalidate(session); CFRelease(session); session=NULL; }
    if (format) { CFRelease(format); format=NULL; }
    parameterSets=nil;
}
static size_t decode(const uint8_t *p,size_t n,uint8_t *dest,size_t cap) {
    const uint8_t *sets[2]={NULL,NULL};
    size_t sizes[2]={0,0};
    NSMutableData *sample=[NSMutableData dataWithCapacity:n];
    size_t offset=startCode(p,n,0);
    while(offset<n) {
        size_t first=offset+3;
        offset=startCode(p,n,first);
        size_t end=offset;
        while(end>first && !p[end-1]) end--;
        if(end<=first)continue;
        int kind=p[first]&31;
        if(kind==7 || kind==8) {
            sets[kind-7]=p+first;
            sizes[kind-7]=end-first;
        } else if(kind==5) {
            uint32_t length=htonl((uint32_t)(end-first));
            [sample appendBytes:&length length:4];
            [sample appendBytes:p+first length:end-first];
        }
    }
    if(!sizes[0]||!sizes[1]||!sample.length)return 0;
    NSMutableData *key=[NSMutableData dataWithBytes:sizes length:sizeof sizes];
    for(int i=0;i<2;i++)[key appendBytes:sets[i] length:sizes[i]];
    if(![key isEqual:parameterSets]) {
        closeDecoder();
        if(CMVideoFormatDescriptionCreateFromH264ParameterSets(NULL,2,sets,sizes,4,&format))return 0;
        CMVideoDimensions size=CMVideoFormatDescriptionGetDimensions(format);
        if(size.width<2||size.height<2||size.width>1920||size.height>1080){closeDecoder();return 0;}
        NSDictionary *attrs=@{(__bridge NSString*)kCVPixelBufferIOSurfacePropertiesKey:@{}};
        if(VTDecompressionSessionCreate(NULL,format,NULL,(__bridge CFDictionaryRef)attrs,NULL,&session)){
            closeDecoder();return 0;
        }
        parameterSets=key;
    }
    CMBlockBufferRef block=NULL;
    if(CMBlockBufferCreateWithMemoryBlock(NULL,sample.mutableBytes,sample.length,kCFAllocatorNull,NULL,0,sample.length,0,&block))return 0;
    CMSampleBufferRef frame=NULL;
    OSStatus status=CMSampleBufferCreateReady(NULL,block,format,1,0,NULL,0,NULL,&frame);
    CFRelease(block);
    if(status)return 0;
    __block NSData *jpeg=nil;
    // No asynchronous decode or temporal processing. Source storage and
    // output are held until the callback has finished.
    status=VTDecompressionSessionDecodeFrameWithOutputHandler(session,frame,0,NULL,
        ^(OSStatus err,VTDecodeInfoFlags flags,CVImageBufferRef image,CMTime pts,CMTime duration){
            if(err||!image)return;
            if(!context)context=[CIContext contextWithOptions:@{kCIContextCacheIntermediates:@NO}];
            CGColorSpaceRef space=CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
            jpeg=[context JPEGRepresentationOfImage:[CIImage imageWithCVPixelBuffer:image]
                colorSpace:space options:@{(__bridge NSString*)kCGImageDestinationLossyCompressionQuality:@0.94}];
            CGColorSpaceRelease(space);
        });
    CFRelease(frame);
    if(status||jpeg.length<4||jpeg.length>cap){closeDecoder();return 0;}
    memcpy(dest,jpeg.bytes,jpeg.length);
    return jpeg.length;
}
size_t loupe_decode(const uint8_t *p,size_t n,uint8_t *dest,size_t cap) {
    @autoreleasepool {
        @synchronized([CIContext class]) {
            @try { return decode(p,n,dest,cap); }
            @catch(NSException *error){closeDecoder();return 0;}
        }
    }
}
