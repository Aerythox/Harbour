# Harbour: Project Handoff

Updated December 7, 2026. Replaces the December 3 handoff (`Inventory Logger Project Handoff.pdf`, kept in this folder for history). Development is under way: the session flow and the on-phone database are built, wired together and tested. Corrected the same day after review by Moe and Bradley.

## Summary

Harbour (formerly Inventory Logger) is an Android app (Kotlin) that logs who takes and returns supplies from an office supply room. People identify themselves by tapping an NFC ID card on the phone. Items are identified by scanning their Harbour QR label (INV-NNNNNN) with the phone's front camera. A session starts with an ID tap, items are scanned, and nothing counts until the same ID taps again ("tap on commit").

The app runs on **one phone on a stand** in the supply room. All data lives **on the phone** in a local SQLite database. There is no server, sync or web dashboard any more.

## What changed since December 3

| Topic | December 3 | Now (December 7) |
| --- | --- | --- |
| Where data lives | PostgreSQL on a server, Room as an offline queue, WorkManager sync | Room/SQLite on the phone is the only database. No backend, no sync. |
| Devices | Several phones possible | One phone, mounted on a stand. Not a kiosk (an ordinary app that is started and set up on the stand). This may change later. |
| Backup | Server | Admin exports the data (.db + .csv) through the Android share sheet. Export is the backup. |
| Item labels | Store barcode if unique, otherwise INV label | **Always INV.** Every item gets an INV QR label. A store barcode is optional reference data only. |
| Label numbers | Postgres sequence on the server | `label_counter` table on the phone (only increases) |
| DB rules | Postgres constraints and permissions | SQLite triggers (`SchemaRules.kt`) |
| Session expiry clock | Server owns expiry | Phone clock. Timer uses elapsedRealtime; the late-confirm window relies on wall clock (open risk). |
| Admin dashboard | In v1, built last | Dropped. Admin work happens on the phone. Where admins review flagged sessions is not designed yet. |
| Diagrams | FigJam board | Mermaid files in `Docs/diagrams/`. FigJam board is outdated and parked. |

## Diagrams and links

Source (`.mmd`) and rendered (`.svg`) files are in `Harbour/Docs/diagrams/`. The live-edit links open each diagram in the Mermaid editor; all links are also stored in `Docs/diagrams/links.json`. Dashed orange boxes mean "decided but not built" or "open".

| # | Diagram | Files | Live edit |
| --- | --- | --- | --- |
| 01 | Architecture | 01-architecture | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNqNVF1v2kAQ_CsrPxFBgvqRl6iN5GAQVgm0BtpKoQ-Hb8FXzJ21d5Siqv-9e2dCipxGvQdkr3dmb2Z3-RXlRmJ0E61Ks88LQQ5myUIDH7tbrklUBXwcTsb9h0U00QixlmSUhKow_GY0CLBOaHkDlSFHQrkO2JwQNWywcpzRAW0cp22UsZtF9K0m90cqwtwpJpndPUVPZYdfuOZQkNwLwjOgP-NBjz_zLxAKiQRb1vFuSd3bNIGcUTBPkwaqF98zakBGO07aIokA6YXHr9CG-xF8UK6Bm8xnjJt5zW0oROVUbs-SUMtnJMxTRq1QuB1hF1o9s62MxaNB9qJRJk1G3uhUlk3BceKvHsut0pAXRuW12gzXyjrWrxxubQf6P30jQAonGhTT_pQppmitN72-RSA5hnpsC5myZLY2HGMDRLkU-eY_1CbxLGb-3LBYXx9amTFb7g-LVs6QQr7fnpsugTXEVeXrCaWRmk5kr5ipx23MHtGHZs5r7xXLfinnzZPil9Lenqi8nXQItsTlXhwspOPPTcA1AxIWWfuN9G9_kruH1iIKVnRh-mnEjQrsvGxLs6MrueyAd927DN85okUZEmhXogVhwZFar5F44i6ORU4FpsM48yPzuJeWWXnACkQXOJide3mV2x-A9WS8B1cg-GK7Kly6JvKbdHl5G0bw7wgsIicqnnktLZjVKrA6A1at9aXSiyigeDjPaXjU6gBv3POBE4S_hADvWB3wVzhPmafh3Q9YHfBPdej4z5Fd11W8HdHvP1FAbNw&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |
| 02a | Session: tap your ID (start) | 02a-tap-your-id | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNqNVe9v2kgQ_VdG7odLJCeFJJeL0KmVa5MGNcUVcDpFxylavGNYYXbR7joUVf3fb3bX2CTXVI3yAfDMe29-PX-LCsUxGkRlpXbFimkLs2wugf5G2f3w5J95NOIVDmDGtrBXtaaf_1zot-92K1EhSAWMb4QE_CqMNQMY4w6ENJZV1QDsCqEU2lifUTDNwbLtFjkYtAbqrY-4Y3rhgD3Q-Tz69xTOzt5Bmkyyb_ModVlrqXbSgzDJgRVWPOH7efQ9CHWRlALzaKwsaFySFNTIY5_xQiLs0c4jzzAdzvpU3xStk9LI8Dmf2RpJmzAQRL9U-d5H_c20FHI5ACb3IKlwH1wwCUXFxMYD-MBaWlFR1DMhVGiQ72QE-Z52gyGsE3lBIh8ct2Qb9ICLisk1zWS_xTAU9-T8B4gpkwVWoDRc98CAoFE2uG66F268H1ixBqvAjTmmgZJquQTDnpC7WbSIFwHxVkhhVm6A9baBuk0IJvGlFRqZRR5GVXNhB3A7mkxnj0n2eTR-TCfDZDbMjoU2sFPig5LRTvG28MmEcFNVV1z-ZmmROuJzTzButO6YCXrPYab3wJYs7FHguE08nBfw831piNNAPNRaaepxuwXCOBldeBCRmHU3WWrj4TkIGwKmlu0NKOkb3KrqNIxk2OcD-2icvM4eQv_P_GtUydFe-X50c1spUeABhEzAoDGCkN7CpCsIN4Z-GH7dKh1O2iACF2yp2QZ6Vz9gpOS6Yhpqg7ohvqcNoLs-KWtbazyFfOcuYiu0twXP6rEr-kwnRBVe9sBpVBUPdzfOZ5DeDdNPwwxmeZY8tE7gi2oW6riMI-oQ6D6FuAc0cNByCEupL3lZUs0VbTMUSpKLbVruD3-N7mcxPCv-si2-gx4rskDF2R7wCWkxyfs8xlKhCe6yY_uGM_8ydNPItyifdcFZS4WlVYTgg9rJUPqhbZ3HnuSTL3fJ-DGnfwo-DVNyt-GTY7j0rbRiQ3DGtajzIY_-yjHm4SYmaOqKbro9SnPc5bCERy8Kdw-2vUj_1G0msNLt0-9gYsiURGdPh5fDK2oOOj7mzrI-Kofcu1jAlNzWeXBwqpBJ5mtMhqXrvSKFWq3xjDNDLzfN9gO4hqs4_Dp4s7i57vev4lLQ6-pNWZZ_lL0XIKg1HB5zxq_b1Juiz_s3caEqOtTm21EubVHsViF2Zhx7o3N6jiOc0cTu3mPX3tgZnqOLvv8Hc6Bkog&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |
| 02b | Session: scanning | 02b-scanning | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNqVVdtu20YQ_ZWB8tAEoR05ql1DLRLQuiSEVcqlKPuh7sOKHFqEVrvG7sqCYOTfO3shRbsu0PJJWu45c2bOzPC5V8gSe8NexeW-WDNlIB_fC6BnMYrT93_e9xYFE6IWD0OolBQGCrZFxe57f32Ak5MvMJvPr5_vezMpN7B7_G2lPn3RFoElWOr73g9PZ-8RAIjQSIWwYsq_dyw3V8TxXe5hy8QBdqI22lEJaeCABqQAs0bgtTZfW8qbK084Fw3NMk3yl-8W-ERqeRMmGV1TSnfrulgTJ0KtoTZfXSgl93oISXrrdMNHEJQoMFGCNszsvJ418hJWBzjIHVS10uZX0KE-wICzFXJ4rIuNpvq8FJLacBwrE6TEsxkpSdLpfAgx55CCrGyOGl0gRiViXCErDzZ5iqdc9kdeSsUzZ1Q2wx4fqeJSBQ3Bgn-WpUWNmCiwqcsfy2SSW7NHXGrUoGuOwvCDdfm1fbZCLkiHnMxbkmehUq1B9pUHxbdxMouvZpMAyq0NeXydpN8ieFCIwmWds43rtAXlw1HBewp20rfPzx_azI-s3yezcXAj8GY58WaTfJmljnrFd76eGZqdEv-LPFit5Ratd8g1Ro5rmd5OsmSaTMa24L8niwXFagTc2f6KQ3i2XaH6L_EjaDorFswBPkEEe6ZpFqiB66omd5ujba01Mb2hOcU9akONQnrZA6tFULVIbLMtnKst7GjpUmyE3AvoDGQaE2CSZfNsCCkNIStLLIekxt-sDW7fILJbYPdoq6LZE0LFKGLThOn0TcZC7ngpfiLRnQ3y6XjsiMyaBtX29CnYdUThfXqnToNXkcc3z7atVRmmgdow7AebGp0HITRzZ-3o3SjUGqa1qPXaT7T3mCZRWB4_eckYjCRNgm4c86aIobtpTa3J0U6QfG7HifoZJfkHZc24fIhAI0L_c3GcK1qy_edmGm3hrlixaZX3XaF142J8OxlZH21JCDiazGaTcSvHUnnY2ccXuHGyGFGMca2tQNo07uVxj9r3HhiudOOFj4H9GTYqRW9uhE9Eq4UGjuTbWiUlx2OWHfi02xOjTk-MGscLV4tTyNUhuOwcobE50LYWVENqfynavKdJStl5C_-lctbr1nLXQYwaDpk2_itAV735XdI3a5lNbm3G36RNkpyEDJ9q3PtUPbTgTOsxVoBKESvnw3dVVbLyItJGyQ0O310WZ-XZZVRILlXz7xWWZsFDy0F1XhYttL86H3weNFD_7xVU0fcyYC_woqqOWDYof2Et1v17hd0zJVrNeLkatODzYrDq9xuw__cKXItKBjC65wh2TwMeuKcDpm0TpdNoNLUl657n11SI7kGW2_RenNw50d0ja3Nkpzyij6xT1fvxN5PlsfA&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |
| 02c | Session: review and confirm | 02c-review-confirm | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNp1VF1v2zAM_CuE97AVSLN-oMNgDBuaxkODtc3gZG2HZQ-KTTdCFCmQ5LRB0f8-UrLjLsPyEMCi7ngkj3pOClNikiaVMo_FQlgP0-FMA_3y7Pbdr1mS40biYwpTsZT6AYQuIUdfW81fSjrvPs3t-89TsYatqS2MhuANFEZX0q76IXZj_IJvS9eeYwm19lIxBLxY92fJ7wM4PPwMd5fj51lytzB8vMbyyyx52emhGzBLBqJYcg5XCM0qZklADo5Zbhs8OpkzZ4QSaYROxApZoXBg1qjRNtjpPUEvojaQGozGoFyZQigYDsBboZ0ovDSaaPdYh7Kq0KL2RB1g74RyBiprVjuRB02mH5OM6htSUwvkTLXD2KTsaS0tgl-gtK4HzvMsVlJj1wHCxoR3Qvq26hOueuLFltkcOhclHuxB_kvfdiC7_05EU463NODEhiZFkVGexcpu8BHWaB0HmcKB8NRrsWsK88BhP_R6g1AJqbCkHP2QI88px1iVXQYSHmeRBv4LU6tSv_Uh9e4Wsvht7NOlsHP22aNUCix6uwVRe7MSXtKs1LbfSblvh74JErjM8Tce9Pjm6yi_bkryYokapMeVg8vsagjzbWOOXojb4HbqQ7xyfns-ujofXGUxKupSelDm4YFz7GU-j7xAi6UpHgBOap48dY6t0chiRSQss9bYFO5bAIjKow1LEnxEJzTAZqtyXJlNmOiqx_-aN6bdwVjZbg85Ts1yPkIHtfdGp9BRONyJZy1R_t_hIDS_JvdekW0cKKz8q-28jpif6Nqr2W3nTRqiDQ9JZ80WcWNaK5_uLTDN2C-C4AlVz05TKJzn7Qx97bhej7rzHJNOouf-8lUf6EXqnqLYkykb6UFI3Rlo_K0pZBIfQlcrn8KkMeUO3yzGk282I_1nEKNSYTPLMyC7W9B8na7FEmK6QgnnhlgBWgsV2Tt9U1WlKD_0nLdmiembj8VxefyxVxhFNmm-9rBm2UDL0-qsLHbQo_nZ6clpC41fr6Bh6j1uVo-3lCW8jlInzDJ5-QPFs_ad&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |
| 03 | Expired session resolution | 03-expired-session | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNptlG1P2zAQx7_KKbzZpPA0EJuijSk0AaKlBbWBbaITcpNLazW1I9uhqxDffWe7DWxaXiX23e_-95TnoJQVBlFQN3JdLpgyUCRTAfSkP27fPUyDCWrNpbCf2ThNPs_U4bnhK1SgmADZmRAMW6J8QhW6S6mgwdrYA6hlJypgBrQhdNfCIcgWxTT49R7298-hoAAFW3Ixh4YL1BFwgyvQaOBudJ-Os8ssTTx2IZuKiF8cABUhepkONSbUGE2nxBuakEBJiTn25gUZwzTIbBh_VYHmokSKrEGXjMQ53uRbdmvTX_K2xSqERs6tLdNOja_GY1akw0dreZsmf4U4h8s8viL_EWKlQeETxzWJ31YR1twsrDqFWjadoQI7LJ1obJliBqFu2BxKul2JHj3u0f7bvrmjPC7S52lw42pDDWk1ZL5XNhIXcHIEKy6-ToMX72kdfCl-ot6mnA9IcG5jl1LUXK1CGN0UcHGX5YVjJRdgFKc6KMDfXBtfi0EjyyUorpcUwvA5ASqYbaBCzecicjYK606jBl6DWRDfuaxRGJixctnn96pqJLei4mSYjSi1uCL9xCw5cUNgYgN2DB39-3U6TiMnNkkn2dXIdmObqPP3zIHPagc-fvBzoOE6zROr-J_ReuM6Rm2kwp3rh97VygcjobUtlp22k27wf4ghp0US8x3ipEcMs8kkG131Pr6pB-QSi40U6KZSu7q57bAhXdpUDwYNhVM0NW5LCX5A8EH-ug1YRRDfx1keX-SpX6VO0G7ymtvRN67dDTKFlVPgNZQN0zpB6pasaCaNkkvcr5imP4RimwjO4DT0p9He7NPZ8fFpWPOmifbquv5YH72B0FSFvgoWFbz8ARmcZZU&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |
| 04 | Register items and export (admin) | 04-register-and-export | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNp1VW1v2zYQ_isH9UMTzHbiocsCYSigRGpjdFYM2RhS1INBiyeLiEwaJB03KPrfd3yJ4iSrP4nkvT3P3XP-kdSKY5ImTacOdcu0hUW-lEC_LJ-efFsmGd8KCXWrRI0pzK0zMWiMUBLOoMKNMBY1CItbA2d_rfXZx-L7TpEVZ5aRyTWTNXb-oUP2gAbI8-IcDOylVfu6RQ4nE97hKSgNDGqmOVi2gxOJBzBiI4dCni6Tf09hOIRl8jLlMqHbjzC_-nH0wqR_9DnnNZ1si7DTiu9r-97AmmmHegCiITtomSsJl8nPAHx-FRLNrdL4ZBzzVMUn4uQL7iyQVwy56gNqbFAj4aWA3aPPX7Kty42N6DpC2mi1BQKGxhJ-Yb3NV7UH1mlk_JGqeUAoQTWuaIMjAv6yrEn5D3RsjR0YgiaRx9LonkortFY6hUXLHFIGN0yv1V4Hj9GvGFEH2bPibagTrgWlerp-W8fzWyygzKYFVeABu_CuBb0XEdcbhRv39T8djcGub3MfDL9bhwxcnkCeR7KqFU0Pal8s23NhU5gsiumqKj5P5ouiKvI-9XOiueO2YaLrSauKqqI012rfcfmeJpssRgTbtkJu4EA91rE45IG9hX4EtmFCPjPiavXR8tvSFV31LilIx8ZvPYQBla836CNN2T1Sh0IvD8K2xJowASmTHJi1rG7dhEp1CMln1aQkcCnczoqyz-_SvmKSSYKAOqLMPmeT0on5itX3YJWfHCDDnZPV6yC5F4N3vMquvxz7HS-D4NrviuB7JP0Yorj71l-bWiPKMIT77Zbpx5RGPawOfURaix0fkDweUItGIH1vBW0cuQmKQroH9CFJUWfwNyMxhbNT2o75IFZxRq2yMP4jPf89JHX9p9E2SPSuiSEgVdJCMmqLB6KLHpsmdGHXEgvPLS7u4gTRisSYKwKcVcWMIM58Yjc14XU0Ci1rgwCHX-k3nE6Heb66uZlOR3z94tmT8MaoNg99CS7PmwbNbyh1nP88W2Sr4m52Wy2K3AfPJNdKcDC-atMihn3jzq5SYQ12tAMNTZilwZON0FunjTcpPx2LJmgmbppeOpF5L_1IQWhXFJOKS8cR65VFfzdy8wtZhfx1x4zJsXG9pKG1Wt3jkDNXvmY0OxfwYRBu03fry4vx-MPArdn0XdM0fzbnr4Kg1vD0zBm_6F0v6zEfXw5q1RGgeDryDdJwJRxfEgkDUvXAbRAXOvn5Hw_bWH8&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |
| 05 | App startup | 05-app-startup | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNpVklFr20AQhP_KoJe24NB3tw3ElgKG4oTULS1VKWtpFR1W9o69sxVT-t-7OsWBCj1Ix-y3s7P3p2h8y8Wy6AY_Nj1pwq6sBfbcvP1ZFzch4OsGjTIlbj_u9f1144cWMZl0Aa9Q9oGFW1CXWLFnJ4-zbvDRjk0SRxcmwUjnuvj1DldX11gZ_IthWXDgkOBlgeA1KblkotnCKkvXJuXn4JQ_c5f8iTUuUX2rHn7g7r7aInKMzktu6iIinaxZ9f1-81CVC8w2flPCJ4gfs8p-8gDHAJLzTFE_wqpJzHHoSV5NrLOJ0kysSVskChE9WwZHSW5A6q2qc-Jiz_G1qLQi1EXphesiA6opzk078BI7Cjj7o2JTzknREyshsD65PAooHqbopOHpFAMdpemn7P6j35IbuH3h3074R_HK7cIGTego0ZD5ws_pkhKmbVkoTBoxXPI09Gxy5m-NtVJbpL0g6FEkf9ll2FNzQPI2NqNTLyl3aD1HbO92dhtMnDP5kCWDO_Gl9ZuYtX40gbOJbfFsWb7QzULx9x9XYNjN&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |
| 06 | Database schema v3, as built | 06-schema-v3 | [Open](https://mermaid.ai/app/plugin/save?state=pako%3AeNqVVU1vozAQ_SsWp12pHFZ76y2bkC1qSivSVHuIhBwzTaw1NmubNFHa_75jSKABZ5XlgvA8z8ebN8MhYCqH4DYIw3ApLbcCbskd1StVaWLYBgpKtt9vCDVkVXFhyZdUqaK1gDZcSfLt61LWDkBPOF1rWiwlwacyCCDv72GoDoTnGaM6N-SWLIMNNcvAB7JQHBFK5H6MAeOiNjBVgmxhOWw5Az9QVx2uNZwDsy46U9JS3t1oLBfhhlEpISdcDkOo-g6tcm4zodY1Ht_92nwwymwN-ww8NB91DKu5XCOx5Ol-cCppAYNDrQSg39HkIU6I0mQxj9JTHp9gxlJbme5YKDxkGqiFPKO2MXwcmTm19drEXBkZmqYeEx4vg2Q6Jot4ckOqsgTNqAGygR1-Sv6ngmvT5cZUw2xPCvkfFjGlOaYi9kgfar_cKHmWRR1OUGMzAyAH_NQiuTaem0aMFycvYVI_p7JxBMUb3RtP-aVWecVstqL6eF2VFrVHxQ2RgDNKVoLK367f6NfjwCuVhlQnlpdRPBv9mEXkLppNyCJ5idJ4GkcT8hDP53Hy0-PRDS92uWu1mxGwBHYoaSTybQOycedE2HocsNrXXGuoytxvaNLO2IbK9bD97VRe2w-3Xs4KGSAaRbVVojbI41OUEJTu0XZRsQivoePHZBqnD8ho9OspTvE9HiXjaDbzMFIn5KkbdiXXYIYGJpTxXcAN98p10TOd9gQYJbZoW-3Pm1jvINRiXnSrrn-vcuLz0Z793yy0t46xcRMwivrOQYD1sercX-gSys79qJbB8-g-cqJLo-dFmlxsDZKSuaXuGTbYZj5518wM2nX8MfR12K35Q39tOSrc6sfdJ_NQSbH3JfmZGl-x6p-axaUgbWb3JXjkjP89ceXuF3QFImOqkhbVfvCR9cp3TUG91dMtzS0VVb20sFT8gbpQWN4J-xF8_AWQvrWe&utm_source=mermaid_app_widget&utm_medium=claude-app-v1) |

FigJam board (**outdated, parked**; the Figma Starter plan's tool-call limit was reached on December 7): https://www.figma.com/board/qoD1kjYazutN4nA0708vb8/Inventory-Logger. It still shows parts of the server design. Use the Mermaid diagrams above instead.

## Current state of the app

Stack: Kotlin, Jetpack Compose with Material3, compileSdk 34, minSdk 26, Kotlin 1.9.0, AGP 8.5. NFC reader mode for cards; CameraX with ML Kit barcode scanning (front camera); Room on SQLite with KSP, schema exported to `app/schemas`.

**Tests:** 109 unit tests pass, including the 13 session-store tests run against both the in-memory and Room stores, and 11 tests for the database rules. The debug APK builds. It has not been installed on the stand phone yet; that needs the user.

**Debug data:** debug builds seed card DEBUG0001 (Test User), DEBUG0002 and items INV-000001 to INV-000007 (INV-000007 has store barcode 4800016644801). They no longer seed an admin, so first-admin setup runs on a fresh debug install too.

### Built

- Idle screen. Card check: "This card isn't registered. Ask an admin to register it." or "This card isn't active. Ask an admin." Card taps are held until the startup cleanup finishes.
- Startup cleanup (`expireLeftovers`): runs when the app's UI is created (a cold start, or a reopen after being closed or swiped away). It expires **every** OPEN session, because at startup any OPEN row is an orphan. If it fails it is ignored; the next session open clears leftovers too (ORPHAN_ON_OPEN).
- Admin choice screen. Returns to Idle after 60 s without a touch; a card tap there hands off to a new sign-in.
- Full session flow: Opening, then Scanning and Reviewing, then Confirmed, Expired, Cancelled or OpenFailed. Draft lines are saved while the session is OPEN.
- Taking and Returning lists. Direction comes from the item's status.
- Blue Returning notice only when the item is held by the person scanning. Held by someone else, unverified or missing gives an amber Warning ("Returning: X (held by Ana)", "(was unverified)", "(was missing)").
- Re-scanning the newest item is silent. Re-scanning an older item shows its notice again.
- Scan errors: "Not added: couldn't look up this item. Scan it again." and "Not added: couldn't save this scan. Scan it again."
- Card taps while scanning: your own card gives Info "Press Finish first, then tap your ID to confirm"; another card opens the takeover dialog (in scanning and review).
- Store barcode scanned in a session: picks the matching INV unit (one is added directly, several open a picker).
- Review warnings on a line: "Held by Ana, returned by you", "Was unverified", "Was marked missing".
- Confirm runs in one database transaction with a conflict check (`status_at_scan`). The conflict message reads: "X changed after you scanned them. Remove them, then tap your ID to confirm the rest.", with a "Remove these" button. Removing them keeps you on review; if the list becomes empty it goes back to scanning with "Scan at least one item first".
- Takeover: "Device in use" with a red "Expire theirs, start mine" button. The body explains that their items become unverified under their name.
- Cancel or Back with items asks "Discard N items? Nothing from this session will be recorded." (Discard / Keep scanning); with 0 items it cancels straight away. Cancel is saved as CANCELLED. If that save fails: "Couldn't cancel. Try again." and the session stays open with its timer running (a cancelled draft is never left OPEN).
- Result screens (Confirmed, Expired, "Couldn't start session… Tap your ID to try again.") return to Idle after 5 s or on Done, and a card tap starts a new sign-in.
- Notices, tones and haptics (spec below).
- Camera: permission asked once per launch; a permanent denial shows "Open settings". A failed start shows "Couldn't start the camera" with Try again.
- Screen kept on while Harbour is in front; portrait lock; dark theme parent (no white flash).
- **Room database, switched on**: `AppContainer` runs on the Room card, item and session repositories, ItemRegistry and DataExporter. Data survives restarts.
- `ItemRegistry` rewritten for Always INV: `productInfo(barcode)` and `register(name, productBarcode?, admin)`.
- Database documentation: `Docs/database/README.md`.
- **Register items** (admin): scan the product's barcode or tap No barcode, name the item (prefilled from the newest unit, "You already have N of these."), then the Registered screen shows the INV code in large type with "Make a label with this code and attach it to the item now." Scanning an INV label here is rejected.
- **Export data** (admin): item summary card, last-export line, "Share export" with a "Preparing export…" spinner, and the share sheet.

### Not built yet

- Late confirm within 30 minutes (the database trigger exists, the UI does not).
- Admin review of flagged sessions (not designed yet).
- **First-admin setup screen**: built to spec (see below).
- **Registering other people's cards:** once an admin exists, no screen adds users or cards. "Ask an admin to register it" has nothing behind it yet. User decided (December 7): a "Register people" screen comes later; several admins will be allowed (later); deactivating someone who holds items warns, then allows. Moe has a PeopleRegistry plan; no schema change needed.
- Sue's design work: fixed colour palette, a large last-scanned area or newest-first list, a bigger timer, all copy moved to `strings.xml`, custom sounds.

## How a session works

1. The phone shows Idle: "Tap your ID". The card is checked: unregistered and inactive cards get their own message.
2. An admin card opens the Admin choice screen (Start session, Register items, Export data). Regular users go straight on.
3. (Future) If the user's own session expired less than 30 minutes ago, the app should offer a late confirm. **Not built: today the app does not check this, and every tap opens a new session.**
4. Any leftover OPEN session is expired first. A new session is saved as OPEN with a 3-minute timer. If the save fails, a result screen says "Couldn't start session… Tap your ID to try again."
5. The front camera scans INV labels. Each code is looked up:
   - AVAILABLE: Taking (green notice).
   - HELD by the scanner: Returning (blue notice).
   - Held by someone else, UNVERIFIED or MISSING: Returning with an amber Warning notice, repeated on the review line.
   - Unknown code, store barcode, or a lookup/save failure: red notice, not added.
   - Already in this session: silent if it is the newest line, otherwise the notice is shown again.
6. The user can remove a line, cancel (asks to discard if there are items; saved as CANCELLED), or finish (needs at least one item). Tapping their own card here gives "Press Finish first, then tap your ID to confirm".
7. Finish shows the review screen with both lists: "Tap your ID to confirm. Nothing is confirmed until you tap."
8. Same ID as the opener: one transaction confirms the session. Taken items become HELD by the opener, returned items become AVAILABLE, and it is audit logged. If an item changed since its scan, the conflict message lists it and nothing is saved until those lines are removed.
9. A different ID while a session is open (scanning or review): "Device in use. Expire theirs, start mine?" Expiring saves their session as EXPIRED and starts the new person's sign-in. If that save fails, the old session stays open: "Couldn't save session expiry. Harbour will retry automatically."
10. When the timer reaches 0 in scanning or review, the session is EXPIRED (see the next section). A haptic pulse warns at 30 s and 10 s.

## Expired session resolution

- Taking lines: the item becomes UNVERIFIED with the opener as holder. Items that changed since their scan are skipped and logged as EXPIRE_ITEM_SKIPPED.
- Returning lines: no change.
- The session then needs review. There is no separate flag column: "needs review" means EXPIRED with no resolution. It can be resolved three ways:
  - **Late confirm** by the opener within 30 minutes (not built; the trigger exists). Phone-clock risk is mitigated by design: it refuses when the clock looks set back (now earlier than the session's closed_at or the newest audit_log time). A clock set forward can only close the window sooner.
  - **Admin decides**, at any time: Confirm with opener, Restore, or Missing. Where this happens in the app is not designed yet.
  - **Scanned back**: anyone returning the item in a later session clears it.
- The Expired screen currently says "…Ask an admin to sort them out." Add "tap your ID within 30 minutes" back once late confirm exists.

## Decisions that are locked

From December 3, still valid:

- Tap on commit: items are drafts until the same ID taps again. A different ID cannot close a session.
- Session timer: 3 minutes. Late-confirm window: 30 minutes, opener only; after that only an admin resolves.
- ID security: card UID only, no PIN.
- One session holds a Taking and a Returning list; direction comes from item status. No transfers between people.
- Expired sessions give provisional custody (UNVERIFIED). Returns on an expired session change nothing.
- Someone else may return an item; it is flagged and the previous holder is stored on the line.
- Only admin cards can register items.
- **Store barcode in a session picks an INV unit** (user, December 7; partly reverses the scan-time rule of Always INV, labels are still INV). One matching unit is added directly, and its notice shows the code. With several, a "Which one is it?" picker lists them by INV code (held by you first), and scanning the label also picks. Built to Sue's spec. Notices include the code, e.g. "Returning: Stapler (INV-000004), held by Ana".
- **The user installs and tests the APK on the phone themselves.**
- First card on a fresh install becomes the admin, after a confirmation (December 7).

Added December 7:

- **Local database on the phone**, no server. One phone. Mounted on a stand, not a kiosk.
- **Backup = export**: a `.db` file and a `.csv` file through the share sheet.
- **Always INV** (confirmed by the user on December 7): every item gets an `INV-NNNNNN` QR label. `product_barcode` is optional reference data (helps prefill names and shows "you already have N"). No relabel step. Scanning a store barcode in a session is rejected with a pointer to the Harbour label.
- Because the phone is mounted, the **tone is the main non-visual cue** and haptics are secondary.
- The conflict message gives no reason clause ("X changed after you scanned them…").
- The Admin export screen shows "Never exported" until the first export.

## First-admin setup

Decided by the user on December 7: on a fresh install, the first card tapped becomes the admin, after a confirmation. Diagram 02a.

- Shown only when the tapped card isn't registered **and** no admin exists. While no admin exists, Idle adds: "New install: the first card tapped sets up the Harbour admin."
- Step 1: "Set up Harbour" / "No admin is set up yet. Make this card the Harbour admin? Admins register items and export data." There is an amber warning card: "Only continue if you're in charge of Harbour. Until an admin exists, any new card can claim this." Buttons: "Make me admin" and "Cancel".
- Step 2: "Your name" (cannot be blank: "Type your name."). Buttons: "Finish setup" and "Back".
- Success: signed in as admin, Admin choice opens with an Info notice: "You're the Harbour admin. Register items to get started." Audit event: FIRST_ADMIN_CREATED.
- Save failed: "Couldn't finish setup. Nothing was saved. Try again." Someone already became admin: the normal unknown-card message. Card already registered: normal sign-in. 60 s idle: back to Idle, nothing saved. A different card tapped: starts over with that card.
- The confirmation is the only guard: until setup is done, anyone with a new card could claim admin.

## Item codes and registration (Always INV)

- `items.code` is text, unique, always `INV-` plus 6 digits (INV-000001). The next number comes from `label_counter` (prefix INV), which can only increase.
- A trigger rejects any code that does not match `INV-[0-9]{6}`, and any product_barcode that is blank or looks like an INV label. The old shared-barcode trigger is removed.
- Register flow (diagram 04): optionally scan the store barcode (saved as `product_barcode`, prefills the name, shows how many you already have), type the name, get the next INV code (ITEM_REGISTERED in the audit log), print the label, and optionally scan it to check that it reads.
- Label printer and label format: **open**.

## Database (on the phone), v3 as built

Final: v3, as built (Room schema version 1). The user confirmed Always INV on December 7. Owner: Moe. Full diagram: 06. Database file `harbour.db`, version 1, foreign keys on, rollback journal (JournalMode.TRUNCATE, not WAL). The schema is in `core/db/Entities.kt`; the rules are in `core/db/SchemaRules.kt`.

- **users**: id, name, role (ADMIN/USER), status, created_at
- **id_cards**: id, user_id, uid (NFC UID, uppercase hex, unique), status, issued_at
- **devices**: id, name, last_seen_at (seeded with one row, "Supply room phone")
- **items**: id, code (INV, unique), product_barcode (optional, never blank or INV), name, status (AVAILABLE/HELD/UNVERIFIED/MISSING), holder_user_id, created_at, updated_at, status_changed_at
- **sessions**: id, opener_user_id, device_id, status (OPEN/CONFIRMED/EXPIRED/CANCELLED), opened_at, expires_at, closed_at, confirmed_at, resolved_by_user_id (admin), resolution
- **session_items**: id, session_id (cascade delete), item_id, action (TAKE/RETURN), status_at_scan, prev_holder_user_id (users), scanned_at; unique on (session_id, item_id)
- **audit_log**: id, session_id, actor_user_id, event_type, details, created_at; append-only, indexed on (event_type, created_at)
- **label_counter**: prefix, last_value

Rules enforced by triggers:

1. Enum columns only accept their listed values.
2. items.code must match `INV-[0-9]{6}`; product_barcode is never blank or an INV label.
3. holder_user_id is set exactly when the item is HELD or UNVERIFIED (required, not only allowed).
4. One OPEN session per device, and sessions must start OPEN. (A trigger, not a partial index, because Room migrations reject indexes Room didn't declare.)
5. Allowed status changes: OPEN to CONFIRMED, EXPIRED or CANCELLED, and EXPIRED to CONFIRMED. Nothing reopens.
6. Late confirm only within 30 minutes, unless resolved_by_user_id is set (an admin can resolve any time).
7. session_items can only change while their session is OPEN.
8. audit_log is append-only.
9. label_counter only goes up and cannot be deleted.
10. Card UIDs are uppercase.

## Notices and feedback

| Kind | Light (container / content) | Dark (container / content) | Icon | Sound |
| --- | --- | --- | --- | --- |
| Taking | #D3F5DC / #0B5323 | #0F3D1E / #B6F0C6 | CheckCircle | TONE_PROP_BEEP |
| Returning | #D6E6FF / #0A3D7A | #0E2F5A / #C9DEFF | CheckCircle | TONE_PROP_BEEP |
| Warning | #FFE8B3 / #5C3B00 | #4A3300 / #FFDF9E | Warning | TONE_PROP_ACK |
| Error | #FFDAD6 / #8C1D18 | #5C1410 / #FFDAD6 | Close | TONE_PROP_NACK |
| Info | surfaceVariant (colour pending) | surfaceVariant | Info | none |

- Tones play for 150 ms on the notification stream. Haptics: CONFIRM/REJECT on API 30+, VIRTUAL_KEY/LONG_PRESS below; LONG_PRESS at 30 s and 10 s left.
- Notices fade after 4 s and go back to the instruction. They are announced through a polite live region. Cards have 12 dp corners.
- Info was added by Bradley for neutral prompts ("Press Finish first, then tap your ID to confirm", "Scan at least one item first"). Accepted; its real colour comes with Sue's palette.

## Export

- Two files: `harbour-YYYY-MM-DD_HHMM.db` (a plain file copy made inside a write transaction; no WAL) and `harbour-items-YYYY-MM-DD_HHMM.csv`.
- CSV: UTF-8 with BOM, CRLF line endings, columns `code,name,status,holder,since,product_barcode,item_id`. Cells starting with a formula character are escaped.
- The files are written to the app's private cache and shared through the Android share sheet. DATA_EXPORTED is written to the audit log after success.
- The screen shows "Never exported" or "Last export prepared: today at 15:02" (yesterday / "3 Dec at 15:02", local time, 24 h), with the hint "Save or send both files somewhere off this phone. Until then they aren't a backup." It says "prepared" because Android cannot tell whether the files were really shared: backing out of the share sheet looks the same.
- The summary card uses `DataExporter.itemSummary()`: "12 items registered: 3 held, 1 unverified, 0 missing" (zero counts stay visible), or "No items registered yet."
- If preparing fails: "Couldn't prepare the export. Nothing on the phone was changed. Try again."

## Open items and risks

- **Phone clock:** mitigated by design (late confirm refuses if the clock went back). Built together with late confirm.
- Where admins review and resolve flagged sessions: not designed.
- Label printer and label format: open.
- The `backend/` module is left over from the server plan. Decided: keep it untouched until the server question comes up again.
- Camera test at arm's length with a printed INV QR on the stand phone: pending a debug install.
- The FigJam board needs a cleanup once Figma access returns, or it can be retired in favour of `Docs/diagrams/`.
- The other `Docs/info` files (README, PROJECT_CONTEXT, PROJECT_STATUS, DECISIONS, CHANGELOG) are empty.

## Next steps

1. **User:** install and test the debug APK on the stand phone.
2. **Sue:** fixed palette (including the Info colour), last-scanned area, bigger timer, `strings.xml` copy, custom sounds; design the admin review of flagged sessions; run the camera test on the stand.
3. **Later:** late confirm (with the clock check); decide on the printer.

## Working notes for the next conversation

- Send code inline in the chat as plain text, not as downloadable files.
- Send diagram source in plain-text code blocks, not mermaid blocks.
- End each reply with a short list of ongoing and unfinished tasks.
- Before changing code, zip a backup of Harbour into `Vertex/Backups` (there is no git yet).
