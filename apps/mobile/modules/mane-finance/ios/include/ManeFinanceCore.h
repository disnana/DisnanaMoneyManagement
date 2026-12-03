#ifndef MANE_FINANCE_CORE_H
#define MANE_FINANCE_CORE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

int64_t mane_finance_open(const uint8_t *packet, size_t length);
void mane_finance_close(int64_t handle);
bool mane_finance_cash_flow(int64_t handle, const uint8_t *from, size_t from_len,
                            const uint8_t *through, size_t through_len, int64_t out[3]);
uint32_t *mane_finance_search(int64_t handle, const uint8_t *query, size_t query_len, uint8_t kind,
                              const uint8_t *from, size_t from_len, const uint8_t *through,
                              size_t through_len, uint32_t offset, uint32_t limit, size_t *out_len);
void mane_finance_search_free(uint32_t *rows, size_t length);

#endif
