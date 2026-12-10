#!/bin/bash
# 编译电脑端焦点监听小程序。注意：每次重新编译签名都会变，系统会把「辅助功能」授权当成新程序，要重新勾一次。
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build
swiftc -O -o build/moonlight-focus main.swift
codesign -s - -f --identifier com.dexuan.moonlight-focus build/moonlight-focus
ls -la build/moonlight-focus
