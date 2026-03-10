#!/bin/bash

# ----- Cleanup -----

rm -f static/*
mkdir -p static
cd static

# ----- Members -----

outfile=static.txt
n=4
f=1

echo ${n} >> ${outfile}
echo ${f} >> ${outfile}

# ----- Member 0 -----

id=0
host=127.0.0.1
port=5050

echo ${id} >> ${outfile}
echo ${host} >> ${outfile}
echo ${port} >> ${outfile}

openssl genrsa -out ${id}.privkey
openssl rsa -in ${id}.privkey -pubout -out ${id}.pubkey

# ----- Member 1 -----

id=1
host=127.0.0.1
port=5051

echo ${id} >> ${outfile}
echo ${host} >> ${outfile}
echo ${port} >> ${outfile}

openssl genrsa -out ${id}.privkey
openssl rsa -in ${id}.privkey -pubout -out ${id}.pubkey

# ----- Member 2 -----

id=2
host=127.0.0.1
port=5052

echo ${id} >> ${outfile}
echo ${host} >> ${outfile}
echo ${port} >> ${outfile}

openssl genrsa -out ${id}.privkey
openssl rsa -in ${id}.privkey -pubout -out ${id}.pubkey

# ----- Member 3 -----

id=3
host=127.0.0.1
port=5053

echo ${id} >> ${outfile}
echo ${host} >> ${outfile}
echo ${port} >> ${outfile}

openssl genrsa -out ${id}.privkey
openssl rsa -in ${id}.privkey -pubout -out ${id}.pubkey
