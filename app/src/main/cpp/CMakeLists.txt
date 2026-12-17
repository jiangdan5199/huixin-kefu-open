cmake_minimum_required(VERSION 3.22.1)
project(huixin_hfp)

# 原生 HFP 协议栈：按子系统拆分到多目录，单文件均控制在 400 行内。
set(HFP_SOURCES
    core/hfp_stack_engine.cpp
    core/hfp_stack_tick.cpp
    core/hfp_stack_peer.cpp
    core/hfp_stack_events.cpp
    hci/hci_packet_builder.cpp
    hci/hci_init_sequence.cpp
    hci/hci_connection.cpp
    hci/hci_event_handlers.cpp
    hci/hci_event_handlers_command_status.cpp
    hci/hci_event_handlers_command_complete.cpp
    hci/hci_event_handlers_connection.cpp
    hci/hci_event_handlers_link_state.cpp
    hci/hci_event_handlers_pairing.cpp
    l2cap/acl_packet_handlers.cpp
    l2cap/acl_packet_handlers_signalling.cpp
    l2cap/acl_packet_handlers_disconnect.cpp
    l2cap/acl_packet_handlers_connect.cpp
    l2cap/acl_packet_handlers_rfcomm.cpp
    l2cap/acl_packet_handlers_rfcomm_session.cpp
    l2cap/acl_packet_handlers_rfcomm_mcc.cpp
    l2cap/sdp_client.cpp
    rfcomm/rfcomm_codec.cpp
    rfcomm/rfcomm_channel.cpp
    hfp/hfp_slc.cpp
    hfp/hfp_at_parser_dispatch.cpp
    hfp/hfp_at_parser_slc.cpp
    hfp/hfp_at_parser_call.cpp
    hfp/hfp_at_parser_call_state.cpp
    sco/sco_profiles.cpp
    sco/sco_audio.cpp
    sco/sco_transport_bridge.cpp
    vendor/realtek/realtek_patch.cpp
    util/byte_utils.cpp
    util/mac_utils.cpp
    util/link_key_store.cpp
    usb/usb_sco_iso_transport.cpp
    usb/usb_sco_iso_transport_framing.cpp
    jni/hfp_stack_jni.cpp
    jni/hfp_jni_events.cpp
)

add_library(huixin_hfp SHARED ${HFP_SOURCES})

target_include_directories(huixin_hfp PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/core
    ${CMAKE_CURRENT_SOURCE_DIR}/hci
    ${CMAKE_CURRENT_SOURCE_DIR}/l2cap
    ${CMAKE_CURRENT_SOURCE_DIR}/rfcomm
    ${CMAKE_CURRENT_SOURCE_DIR}/hfp
    ${CMAKE_CURRENT_SOURCE_DIR}/sco
    ${CMAKE_CURRENT_SOURCE_DIR}/vendor/realtek
    ${CMAKE_CURRENT_SOURCE_DIR}/util
    ${CMAKE_CURRENT_SOURCE_DIR}/usb
    ${CMAKE_CURRENT_SOURCE_DIR}/jni
)

target_compile_features(huixin_hfp PRIVATE cxx_std_20)

# 拆分为多编译单元后，用 LTO 回收跨文件内联与体积，并显式启用 16 KB ELF 页对齐以兼容 Android 15+/16。
target_compile_options(huixin_hfp PRIVATE -flto)
target_link_options(huixin_hfp PRIVATE -flto -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)

find_library(log-lib log)

target_link_libraries(huixin_hfp ${log-lib})
