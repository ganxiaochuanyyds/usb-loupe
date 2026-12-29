#include <stdint.h>
#include <stddef.h>
void loupe_start(const char * _Nonnull);
void loupe_stop(void);
void loupe_forget(void);
int32_t loupe_state(void);
size_t loupe_invite(uint8_t * _Nonnull, size_t);
void loupe_command(uint32_t);
void loupe_take(void (* _Nonnull)(const uint8_t * _Nonnull, size_t));
