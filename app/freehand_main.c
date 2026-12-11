/* Android bionic supplies the executable startup code. CPython owns interpreter setup. */
extern int Py_BytesMain(int, char **);
int main(int argc, char **argv) {
    return Py_BytesMain(argc, argv);
}
